package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.AesGcm;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.crypto.KeyDerivation;
import com.chua.shield.support.crypto.ShieldKeyBox;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseCodec;
import com.chua.shield.support.license.LicenseKeyFiles;
import com.chua.shield.support.license.LicensePayload;
import com.chua.shield.support.runtime.ShieldBootstrap;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.FileProcessContext;
import com.chua.shield.support.spi.ShieldArchiveHandler;
import com.chua.shield.support.spi.ShieldEntry;
import com.chua.shield.support.spi.ShieldFileProcessor;
import com.chua.shield.support.spi.ShieldProcessors;
import com.chua.shield.support.spi.ShieldSources;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 把可执行包打成受保护 jar。
 *
 * <pre>
 * java -jar app-shield.jar  →  ShieldBootstrap
 *                              → 校验 Ed25519 许可证 + 机器指纹
 *                              → 选择密钥提供者（JVM 内 / 原生进程）
 *                              → ShieldClassLoader 按需解密 class/资源
 *                              → 反射调用原 Main-Class
 * </pre>
 *
 * <p>归档形态（普通 jar / Spring Boot fat jar …）由 {@link ShieldArchiveHandler} SPI 展开为统一逻辑条目；
 * 条目按后缀交给 {@link ShieldFileProcessor} SPI 决定转换方式与是否加密。新增框架或文件类型只需新增 SPI 实现并登记索引。</p>
 */
public final class JarShieldPackager {

    private JarShieldPackager() {
    }

    public static ShieldOptions.Result pack(Path input, Path output, ShieldOptions options) {
        Path source = input.toAbsolutePath().normalize();
        Path target = output.toAbsolutePath().normalize();
        if (!Files.exists(source)) {
            throw new ShieldException("输入不存在：" + source);
        }
        if (source.equals(target)) {
            throw new ShieldException("输出不能覆盖输入：" + target);
        }

        LicenseKeyFiles.Pair keys = LicenseKeyFiles.read(options.keyFile());
        String binding = options.effectiveBinding();
        long now = System.currentTimeMillis();
        long notAfter = options.validityDays() > 0
                ? now + options.validityDays() * 86_400_000L
                : 0L;
        LicensePayload payload = new LicensePayload(options.appId(), now, notAfter, List.of(binding));
        LicenseCodec.Issued issued = LicenseCodec.issue(keys, payload);

        byte[] master = CryptoSupport.random(32);
        byte[] keyBox;
        try {
            keyBox = ShieldKeyBox.seal(master, binding, CryptoSupport.sha256(issued.payloadBytes()), issued.signature());
        } finally {
            CryptoSupport.zeroize(master);
        }

        String realMain;
        ShieldArchiveHandler handler;
        ArchivePlan plan;
        Manifest sourceManifest;
        try (ArchiveSource archive = ShieldSources.open(source)) {
            sourceManifest = archive.manifest();
            handler = ShieldProcessors.archiveHandlerFor(archive);
            plan = handler.plan(archive);
            realMain = options.mainClass() != null ? options.mainClass() : plan.realMain();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ShieldException("读取输入归档失败：" + source, e);
        }
        if (realMain == null) {
            realMain = "";
        }
        if (options.rename() && realMain.isBlank()) {
            throw new ShieldException("启用重命名混淆时必须指定主类（--main / withMainClass），"
                    + "否则启动器无法得知被重命名后的主类");
        }

        Path parent = target.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            throw new ShieldException("创建输出目录失败：" + parent, e);
        }
        Path temp = target.resolveSibling(target.getFileName() + ".shield-tmp");

        int encryptedClasses = 0;
        int plaintextClasses = 0;
        int encryptedResources = 0;
        int plaintextResources = 0;
        int renamedClasses = 0;
        String keyProvider = options.nativeKey() ? "native" : "java";
        Map<String, byte[]> vmBlobs = new LinkedHashMap<>();
        List<String> resourceNames = new ArrayList<>();
        String manifestClassPath = buildClassPath(source, target, sourceManifest, handler.name());
        try {
            byte[] masterKey = ShieldKeyBox.open(keyBox, binding,
                    CryptoSupport.sha256(issued.payloadBytes()), issued.signature());
            byte[] stringKey = KeyDerivation.entryKey(masterKey, binding, ShieldFormat.STRING_LABEL);
            byte[] numberKey = options.obscureNumbers() ? CryptoSupport.random(16) : null;
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(temp))) {
                Set<String> written = new HashSet<>();
                writeManifest(out, sourceManifest, realMain, options, keyProvider, handler.name(),
                        manifestClassPath);
                written.add("META-INF/MANIFEST.MF");
                put(out, written, ShieldFormat.LICENSE_ENTRY, issued.token());
                put(out, written, ShieldFormat.KEY_ENTRY, keyBox);
                if (!realMain.isBlank()) {
                    put(out, written, ShieldFormat.MAIN_ENTRY,
                            sealEntry(masterKey, binding, ShieldFormat.MAIN_LABEL,
                                    realMain.getBytes(StandardCharsets.UTF_8)));
                }
                String flags = "antiDebug=" + options.antiDebug() + "\n";
                put(out, written, ShieldFormat.FLAGS_ENTRY,
                        sealEntry(masterKey, binding, ShieldFormat.FLAGS_LABEL,
                                flags.getBytes(StandardCharsets.UTF_8)));
                if (numberKey != null) {
                    put(out, written, ShieldFormat.NUMBER_ENTRY,
                            sealEntry(masterKey, binding, ShieldFormat.NUMBER_LABEL, numberKey));
                }

                Map<String, String> renameMap = options.rename()
                        ? buildRenameMap(plan, realMain)
                        : Map.of();
                MemberNames memberNames = options.renameMembers()
                        ? buildMemberRenameMap(plan)
                        : new MemberNames(Map.of(), Map.of());
                Remapper remapper = renameMap.isEmpty() && memberNames.methods().isEmpty()
                        && memberNames.fields().isEmpty()
                        ? null : new ShieldRemapper(renameMap, memberNames.methods(), memberNames.fields());

                for (ShieldEntry entry : plan.entries()) {
                    String name = entry.name();
                    if (skip(name)) {
                        continue;
                    }
                    if (name.endsWith(".class")) {
                        if (ShieldFormat.isPlaintextClass(name)) {
                            put(out, written, name, entry.content());
                            plaintextClasses++;
                            continue;
                        }
                        String originalDotted = classOf(name);
                        String internal = originalDotted.replace('.', '/');
                        byte[] classBytes = entry.content();
                        String newInternal = internal;
                        if (remapper != null) {
                            classBytes = remap(classBytes, remapper);
                            if (renameMap.containsKey(internal)) {
                                newInternal = renameMap.get(internal);
                                renamedClasses++;
                            }
                        }
                        String className = newInternal.replace('/', '.');
                        String label = "class:" + className;
                        Set<String> vmpMethods = vmpMethodsFor(options.vmpRules(), originalDotted);
                        TransformSpec spec = new TransformSpec(stringKey, numberKey, options.obscureStrings(),
                                options.obscureNumbers(), options.controlFlow(), options.padding(),
                                options.stripDebug(), vmpMethods, options.vmpAll(), vmBlobs);
                        ShieldFileProcessor processor = ShieldProcessors.fileProcessorFor(name, classBytes);
                        byte[] processed = processor.process(name, classBytes, new FileProcessContext(spec));
                        put(out, written, ShieldFormat.classEntry(className),
                                sealEntry(masterKey, binding, label, processed));
                        encryptedClasses++;
                    } else if (shouldEncryptResource(name, entry.content(), options)) {
                        String label = "resource:" + name;
                        ShieldFileProcessor processor = ShieldProcessors.fileProcessorFor(name, entry.content());
                        TransformSpec spec = new TransformSpec(stringKey, numberKey, options.obscureStrings(),
                                options.obscureNumbers(), options.controlFlow(), options.padding(),
                                options.stripDebug(), Set.of(), false, vmBlobs);
                        byte[] processed = processor.process(name, entry.content(), new FileProcessContext(spec));
                        put(out, written, ShieldFormat.resourceEntry(name),
                                sealEntry(masterKey, binding, label, processed));
                        resourceNames.add(name);
                        encryptedResources++;
                    } else {
                        put(out, written, name, entry.content());
                        plaintextResources++;
                    }
                }
                // VMP 程序作为加密资源写入
                for (Map.Entry<String, byte[]> vm : vmBlobs.entrySet()) {
                    String resourceName = "META-INF/shield/vm/" + vm.getKey() + ".bin";
                    put(out, written, ShieldFormat.resourceEntry(resourceName),
                            sealEntry(masterKey, binding, "resource:" + resourceName, vm.getValue()));
                    encryptedResources++;
                }
                // 加密资源索引（逻辑名列表，加密存放），供 ShieldClassLoader 提供 getResource/getResources URL
                if (!resourceNames.isEmpty()) {
                    String index = String.join("\n", resourceNames);
                    put(out, written, ShieldFormat.RESOURCE_INDEX_ENTRY,
                            sealEntry(masterKey, binding, ShieldFormat.RESOURCE_INDEX_LABEL,
                                    index.getBytes(StandardCharsets.UTF_8)));
                }
                // 引导与密码学实现必须随包携带，否则 java -jar 找不到 Main-Class
                plaintextClasses += writeRuntimeClasses(out, written);
                putNativeHelper(out, written, target, options);
            } finally {
                CryptoSupport.zeroize(stringKey);
                CryptoSupport.zeroize(numberKey);
                CryptoSupport.zeroize(masterKey);
            }
            move(temp, target);
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new ShieldException("写入受保护 jar 失败：" + target, e);
        } catch (RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }

        return new ShieldOptions.Result(target, handler.name(), encryptedClasses, plaintextClasses,
                encryptedResources, plaintextResources, vmBlobs.size(),
                renamedClasses, binding, keyProvider);
    }

    private static Set<String> vmpMethodsFor(Set<String> rules, String dottedClassName) {
        Set<String> methods = new HashSet<>();
        for (String rule : rules) {
            int hash = rule.indexOf('#');
            String cls = hash < 0 ? rule : rule.substring(0, hash).trim();
            String method = hash < 0 ? "*" : rule.substring(hash + 1).trim();
            if ("*".equals(cls) || cls.equals(dottedClassName)) {
                methods.add(method);
            }
        }
        return methods;
    }

    /**
     * 重命名映射：除真实主类与明文引导类外的业务类统一改成短名 {@code x/<base36>}。
     */
    private static Map<String, String> buildRenameMap(ArchivePlan plan, String realMain) {
        String mainInternal = realMain.replace('.', '/');
        List<String> originals = new ArrayList<>();
        for (ShieldEntry entry : plan.entries()) {
            String name = entry.name();
            if (!name.endsWith(".class") || ShieldFormat.isPlaintextClass(name) || skip(name)) {
                continue;
            }
            String internal = classOf(name).replace('.', '/');
            if (internal.equals(mainInternal) || internal.startsWith("com/chua/shield/support/")) {
                continue;
            }
            originals.add(internal);
        }
        originals.sort(String::compareTo);
        Map<String, String> map = new LinkedHashMap<>();
        int index = 0;
        for (String original : originals) {
            map.put(original, "x/" + base36(index++));
        }
        return map;
    }

    private static String base36(int value) {
        return Integer.toString(value, 36);
    }

    /** 成员名重命名映射：methods 键为 {@code owner#name+desc}，fields 键为 {@code owner#name}。 */
    private record MemberNames(Map<String, String> methods, Map<String, String> fields) {
    }

    /**
     * 收集 private 实例/静态方法（排除构造器与类初始化器）和 private 字段（排除 serialVersionUID）。
     * 只动 private 成员，不触碰公开 API、覆写方法或接口实现。
     */
    private static MemberNames buildMemberRenameMap(ArchivePlan plan) {
        Map<String, String> methods = new LinkedHashMap<>();
        Map<String, String> fields = new LinkedHashMap<>();
        int methodCounter = 0;
        int fieldCounter = 0;
        for (ShieldEntry entry : plan.entries()) {
            String name = entry.name();
            if (!name.endsWith(".class") || ShieldFormat.isPlaintextClass(name) || skip(name)) {
                continue;
            }
            ClassNode node = new ClassNode();
            try {
                new ClassReader(entry.content()).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            } catch (RuntimeException ignored) {
                continue;
            }
            for (FieldNode field : node.fields) {
                if ((field.access & Opcodes.ACC_PRIVATE) != 0
                        && !"serialVersionUID".equals(field.name)) {
                    fields.putIfAbsent(node.name + "#" + field.name, "f" + (fieldCounter++));
                }
            }
            for (MethodNode method : node.methods) {
                if ((method.access & Opcodes.ACC_PRIVATE) != 0 && !method.name.startsWith("<")) {
                    methods.putIfAbsent(node.name + "#" + method.name + method.desc,
                            "m" + (methodCounter++));
                }
            }
        }
        return new MemberNames(methods, fields);
    }

    /**
     * 类名映射 + private 成员名映射的合并 Remapper。
     */
    private static final class ShieldRemapper extends Remapper {
        private final Map<String, String> classes;
        private final Map<String, String> methods;
        private final Map<String, String> fields;
        private final Map<String, String> reverseClasses = new HashMap<>();

        private ShieldRemapper(Map<String, String> classes,
                               Map<String, String> methods,
                               Map<String, String> fields) {
            this.classes = classes;
            this.methods = methods;
            this.fields = fields;
            classes.forEach((from, to) -> reverseClasses.put(to, from));
        }

        @Override
        public String map(String internalName) {
            return classes.getOrDefault(internalName, internalName);
        }

        @Override
        public String mapMethodName(String owner, String name, String descriptor) {
            String mapped = methods.get(owner + "#" + name + descriptor);
            if (mapped == null && reverseClasses.containsKey(owner)) {
                mapped = methods.get(reverseClasses.get(owner) + "#" + name + descriptor);
            }
            return mapped == null ? name : mapped;
        }

        @Override
        public String mapFieldName(String owner, String name, String descriptor) {
            String mapped = fields.get(owner + "#" + name);
            if (mapped == null && reverseClasses.containsKey(owner)) {
                mapped = fields.get(reverseClasses.get(owner) + "#" + name);
            }
            return mapped == null ? name : mapped;
        }
    }

    private static byte[] remap(byte[] classBytes, Remapper remapper) {
        ClassReader reader = new ClassReader(classBytes);
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new ClassRemapper(writer, remapper), 0);
        return writer.toByteArray();
    }

    private static void writeManifest(ZipOutputStream out, Manifest source,
                                      String realMain, ShieldOptions options,
                                      String keyProvider, String handlerName,
                                      String classPath) throws IOException {
        // 只写白名单属性：不复制源清单（Start-Class/Main-Class 等会泄露真实主类名与框架元数据）
        Manifest manifest = new Manifest();
        Attributes main = manifest.getMainAttributes();
        main.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        main.put(Attributes.Name.MAIN_CLASS, ShieldFormat.BOOTSTRAP_CLASS);
        main.put(new Attributes.Name(ShieldFormat.ATTR_APP_ID), options.appId());
        main.put(new Attributes.Name(ShieldFormat.ATTR_FORMAT), ShieldFormat.VERSION);
        main.put(new Attributes.Name(ShieldFormat.ATTR_KEY_PROVIDER), keyProvider);
        if (options.nativeKey()) {
            main.put(new Attributes.Name(ShieldFormat.ATTR_KEY_HELPER), options.keyHelper());
        }
        if (classPath != null && !classPath.isBlank()) {
            main.put(Attributes.Name.CLASS_PATH, classPath);
        }

        ZipEntry entry = new ZipEntry("META-INF/MANIFEST.MF");
        out.putNextEntry(entry);
        manifest.write(out);
        out.closeEntry();
    }

    /**
     * 解析并重写清单 Class-Path：相对输出 jar 所在目录，使 Spring Boot thin 布局（lib 资源分离）
     * 与普通 jar 的外部依赖在输出到其它目录时仍能找到。
     *
     * <p>Spring Boot thin jar 没有清单 Class-Path 时，自动扫描输入同目录的 {@code lib/*.jar}。</p>
     */
    private static String buildClassPath(Path source, Path target, Manifest sourceManifest, String handlerName) {
        if (!List.of("jar", "directory", "osgi", "spring-boot").contains(handlerName)) {
            return null;
        }
        Path inputBase = Files.isDirectory(source) ? source : source.getParent();
        if (inputBase == null) {
            return null;
        }
        List<String> entries = new ArrayList<>();
        if (sourceManifest != null) {
            String classPath = sourceManifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            if (classPath != null && !classPath.isBlank()) {
                for (String part : classPath.trim().split("\\s+")) {
                    if (!part.isBlank()) {
                        entries.add(part.trim());
                    }
                }
            }
        }
        if ("spring-boot".equals(handlerName) && entries.isEmpty()) {
            Path libDir = inputBase.resolve("lib");
            if (Files.isDirectory(libDir)) {
                try (Stream<Path> files = Files.list(libDir)) {
                    files.filter(Files::isRegularFile)
                            .filter(path -> path.getFileName().toString().endsWith(".jar"))
                            .sorted()
                            .forEach(path -> entries.add("lib/" + path.getFileName()));
                } catch (IOException ignored) {
                    // 扫描失败则保持无 Class-Path
                }
            }
        }
        if (entries.isEmpty()) {
            return null;
        }
        Path outputDir = target.getParent() == null ? Path.of("").toAbsolutePath() : target.getParent();
        List<String> rewritten = new ArrayList<>();
        for (String entry : entries) {
            try {
                URI uri = URI.create(entry);
                if (uri.isAbsolute()) {
                    rewritten.add(entry);
                    continue;
                }
            } catch (Exception ignored) {
                // 非 URI，按相对路径处理
            }
            Path resolved = inputBase.resolve(entry).normalize();
            if (!Files.exists(resolved)) {
                continue;
            }
            try {
                Path relative = outputDir.relativize(resolved);
                rewritten.add(relative.toString().replace('\\', '/').replace(" ", "%20"));
            } catch (Exception e) {
                rewritten.add(resolved.toUri().toString());
            }
        }
        return rewritten.isEmpty() ? null : String.join(" ", rewritten);
    }

    private static boolean skip(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        if (upper.equals("META-INF/MANIFEST.MF")) {
            return true;
        }
        if (upper.startsWith("META-INF/SHIELD/")) {
            return true;
        }
        if (!upper.startsWith("META-INF/")) {
            return false;
        }
        return upper.endsWith(".SF") || upper.endsWith(".RSA")
                || upper.endsWith(".DSA") || upper.endsWith(".EC");
    }

    /**
     * 按条目身份派生密钥并加密，派生密钥用完立即清零。
     */
    private static byte[] sealEntry(byte[] masterKey, String binding, String label, byte[] plaintext) {
        byte[] entryKey = KeyDerivation.entryKey(masterKey, binding, label);
        try {
            return AesGcm.seal(entryKey, plaintext, CryptoSupport.ascii(label));
        } finally {
            CryptoSupport.zeroize(entryKey);
        }
    }

    /**
     * 资源是否加密：文件处理器声明敏感（java/yaml/properties/json/xml/html/text/jar），
     * 或打包选项 {@code encryptSuffixes} 命中。
     */
    private static boolean shouldEncryptResource(String name, byte[] content, ShieldOptions options) {
        if (!options.encryptResources() || ShieldFormat.isPlaintextResource(name)) {
            return false;
        }
        ShieldFileProcessor processor = ShieldProcessors.fileProcessorFor(name, content);
        if (processor.sensitive()) {
            return true;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String suffix : options.encryptSuffixes()) {
            if (lower.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static String classOf(String entryName) {
        return entryName.substring(0, entryName.length() - ".class".length()).replace('/', '.');
    }

    private static void put(ZipOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
    }

    /**
     * 写入并登记条目名；重复条目（例如输入 jar 自带同名引导类）直接跳过，避免 ZipException。
     */
    private static void put(ZipOutputStream out, Set<String> written, String name, byte[] data) throws IOException {
        if (!written.add(name)) {
            return;
        }
        put(out, name, data);
    }

    /**
     * 原生密钥模式下，把与受保护 jar 同目录的 keyholder 可执行文件一并放进 jar 的
     * {@code META-INF/shield/helper/} 中（运行时由 -Dshield.keyhelper 或同目录文件解析）。
     */
    private static void putNativeHelper(ZipOutputStream out, Set<String> written,
                                        Path target, ShieldOptions options) throws IOException {
        if (!options.nativeKey()) {
            return;
        }
        Path helper = Path.of(options.keyHelper());
        if (!helper.isAbsolute() && target.getParent() != null) {
            helper = target.getParent().resolve(helper);
        }
        if (!Files.isRegularFile(helper)) {
            throw new ShieldException("启用原生密钥进程（--native-key）但找不到 helper：" + helper
                    + "，请用 --key-helper 指定 shield-keyholder 可执行文件路径");
        }
        put(out, written, "META-INF/shield/helper/" + helper.getFileName(),
                Files.readAllBytes(helper));
        Path dir = helper.toAbsolutePath().getParent();
        if (dir != null) {
            try (Stream<Path> siblings = Files.list(dir)) {
                for (Path sibling : siblings.filter(Files::isRegularFile).toList()) {
                    String fileName = sibling.getFileName().toString();
                    if (fileName.equals(helper.getFileName().toString())) {
                        continue;
                    }
                    String lower = fileName.toLowerCase(Locale.ROOT);
                    if (lower.endsWith(".dll") || lower.endsWith(".so")) {
                        put(out, written, "META-INF/shield/helper/" + fileName,
                                Files.readAllBytes(sibling));
                    }
                }
            }
        }
    }

    /**
     * 把本模块的引导与密码学实现以明文写进受保护 jar。
     *
     * <p>{@code java -jar} 先要加载 Main-Class，这部分类必须明文可读；它们不含业务代码，
     * 只做许可证校验与按需解密，因此是「保护器不能被自己加密」的必要代价。</p>
     *
     * @return 新增的明文类数量
     */
    private static int writeRuntimeClasses(ZipOutputStream out, Set<String> written) throws IOException {
        URL location = ShieldBootstrap.class.getProtectionDomain().getCodeSource().getLocation();
        if (location == null) {
            throw new ShieldException("无法定位 shield 运行时类（runtime classes location is null）");
        }
        Path root;
        try {
            root = Path.of(location.toURI());
        } catch (Exception e) {
            throw new ShieldException("无法定位 shield 运行时类：" + location, e);
        }
        int copied = 0;
        if (Files.isDirectory(root)) {
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.filter(Files::isRegularFile).toList()) {
                    String name = root.relativize(path).toString().replace('\\', '/');
                    if (!ShieldFormat.isPlaintextClass(name) || written.contains(name)) {
                        continue;
                    }
                    put(out, written, name, Files.readAllBytes(path));
                    copied++;
                }
            }
        } else {
            try (JarFile runtime = new JarFile(root.toFile())) {
                Enumeration<? extends ZipEntry> entries = runtime.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory() || !ShieldFormat.isPlaintextClass(name) || written.contains(name)) {
                        continue;
                    }
                    try (var in = runtime.getInputStream(entry)) {
                        put(out, written, name, in.readAllBytes());
                    }
                    copied++;
                }
            }
        }
        return copied;
    }

    private static void move(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 清理失败不影响原始异常
        }
    }

    /**
     * 供命令行打印统计用。
     */
    public static void printSummary(ShieldOptions.Result result, OutputStream out) throws IOException {
        for (String line : result.summary()) {
            out.write((line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
        }
        out.flush();
    }
}
