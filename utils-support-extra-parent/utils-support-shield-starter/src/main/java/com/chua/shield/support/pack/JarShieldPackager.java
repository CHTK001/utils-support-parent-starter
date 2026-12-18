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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 把普通可执行 jar 打成受保护 jar。
 *
 * <pre>
 * java -jar app-shield.jar  →  ShieldBootstrap
 *                              → 校验 Ed25519 许可证 + 机器指纹
 *                              → 解密主密钥信封
 *                              → ShieldClassLoader 按需解密 class/资源
 *                              → 反射调用原 Main-Class
 * </pre>
 *
 * <p>只支持普通 jar；Spring Boot fat jar（{@code BOOT-INF/lib}）与多版本 jar 不支持，
 * 因为嵌套 jar 的类由 Spring 自己的加载器读取，不经过本模块的解密器。遇到这类输入直接报错，
 * 不做「看起来成功但运行时缺类」的假成功。</p>
 */
public final class JarShieldPackager {

    private JarShieldPackager() {
    }

    public static ShieldOptions.Result pack(Path input, Path output, ShieldOptions options) {
        Path source = input.toAbsolutePath().normalize();
        Path target = output.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) {
            throw new ShieldException("输入 jar 不存在：" + source);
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
        Manifest sourceManifest;
        try (JarFile zip = new JarFile(source.toFile())) {
            rejectMultiRelease(zip);
            sourceManifest = zip.getManifest();
        } catch (IOException e) {
            throw new ShieldException("读取输入 jar 失败：" + source, e);
        }
        if (sourceManifest == null) {
            throw new ShieldException("输入 jar 缺少 MANIFEST：" + source);
        }
        realMain = sourceManifest.getMainAttributes().getValue(Attributes.Name.MAIN_CLASS);
        if (realMain == null || realMain.isBlank()) {
            throw new ShieldException("输入 jar 缺少 Main-Class，无法确定入口");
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
        try {
            // 主密钥派生需要明文缓冲，解密完成后立即清零
            byte[] masterKey = ShieldKeyBox.open(keyBox, binding,
                    CryptoSupport.sha256(issued.payloadBytes()), issued.signature());
            byte[] stringKey = KeyDerivation.entryKey(masterKey, binding, ShieldFormat.STRING_LABEL);
            if (Boolean.getBoolean("shield.debug")) {
                System.out.println("[shield-debug] pack binding=" + binding
                        + " master=" + CryptoSupport.hex(CryptoSupport.sha256(masterKey)));
                System.out.println("[shield-debug] pack demo.Hello key=" + CryptoSupport.hex(CryptoSupport.sha256(
                        KeyDerivation.entryKey(masterKey, binding, "class:demo.Hello"))));
            }
            try (ZipFile zip = new ZipFile(source.toFile());
                 ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(temp))) {
                Set<String> written = new HashSet<>();
                writeManifest(out, sourceManifest, realMain, options.appId());
                written.add("META-INF/MANIFEST.MF");
                put(out, written, ShieldFormat.LICENSE_ENTRY, issued.token());
                put(out, written, ShieldFormat.KEY_ENTRY, keyBox);

                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory() || skip(name)) {
                        continue;
                    }
                    byte[] data = read(zip, entry);
                    if (name.endsWith(".class")) {
                        if (ShieldFormat.isPlaintextClass(name)) {
                            put(out, written, name, data);
                            plaintextClasses++;
                        } else {
                            byte[] rewritten = ClassShieldTransformer.transform(
                                    data, stringKey, options.obscureStrings(), options.padding());
                            put(out, written, ShieldFormat.classEntry(classOf(name)),
                                    AesGcm.seal(masterKey, rewritten,
                                            CryptoSupport.ascii("class:" + classOf(name))));
                            encryptedClasses++;
                        }
                    } else if (shouldEncryptResource(name, options)) {
                        put(out, written, ShieldFormat.resourceEntry(name),
                                AesGcm.seal(masterKey, data, CryptoSupport.ascii("resource:" + name)));
                        encryptedResources++;
                    } else {
                        put(out, written, name, data);
                        plaintextResources++;
                    }
                }
                // 引导与密码学实现必须随包携带，否则 java -jar 找不到 Main-Class
                plaintextClasses += writeRuntimeClasses(out, written);
            } finally {
                CryptoSupport.zeroize(stringKey);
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

        return new ShieldOptions.Result(target, encryptedClasses, plaintextClasses,
                encryptedResources, plaintextResources, binding);
    }

    private static void rejectMultiRelease(ZipFile zip) {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            if (entries.nextElement().getName().startsWith("META-INF/versions/")) {
                throw new ShieldException("不支持多版本（multi-release）jar，请先用普通 jar 打包");
            }
        }
    }

    private static void writeManifest(ZipOutputStream out, Manifest source,
                                      String realMain, String appId) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().putAll(source.getMainAttributes());
        Attributes main = manifest.getMainAttributes();
        main.put(Attributes.Name.MAIN_CLASS, ShieldFormat.BOOTSTRAP_CLASS);
        main.put(new Attributes.Name(ShieldFormat.ATTR_MAIN), realMain);
        main.put(new Attributes.Name(ShieldFormat.ATTR_APP_ID), appId);
        main.put(new Attributes.Name(ShieldFormat.ATTR_FORMAT), ShieldFormat.VERSION);
        // 旧签名声明会指向已被删除的摘要文件，必须去掉
        main.remove(new Attributes.Name("Signature-Version"));
        main.remove(new Attributes.Name("Magic"));

        ZipEntry entry = new ZipEntry("META-INF/MANIFEST.MF");
        out.putNextEntry(entry);
        manifest.write(out);
        out.closeEntry();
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

    private static boolean shouldEncryptResource(String name, ShieldOptions options) {
        if (!options.encryptResources() || ShieldFormat.isPlaintextResource(name)) {
            return false;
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

    private static byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.max(1024, (int) Math.min(entry.getSize(), 1 << 20)));
            in.transferTo(buffer);
            return buffer.toByteArray();
        }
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
                    put(out, written, name, read(runtime, entry));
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
            out.write((line + System.lineSeparator()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        out.flush();
    }
}
