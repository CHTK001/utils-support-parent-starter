package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseKeyFiles;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 链式初始化、重命名/控制流/调试剥离组合、VMP 虚拟化、原生密钥进程与 Spring Boot services 合并的端到端验证。
 */
class AdvancedProtectionTest {

    private static final String APP_SOURCE = """
            package demo;

            public final class App {
                public static void main(String[] args) {
                    System.out.println("secret=" + Secret.value() + "|calc=" + new Calc().compute(10));
                }
            }
            """;

    private static final String SECRET_SOURCE = """
            package demo;

            public final class Secret {
                public static String value() {
                    return "TOP-SECRET-88";
                }
            }
            """;

    private static final String CALC_SOURCE = """
            package demo;

            public final class Calc {
                private final int base = 7;

                public int compute(int n) {
                    int sum = 0;
                    for (int i = 0; i < n; i++) {
                        if (i % 2 == 0) {
                            sum += i;
                        } else {
                            sum += 1;
                        }
                    }
                    return sum + base;
                }
            }
            """;

    private static final String BOOT_TAG_SOURCE = """
            package demo;

            public interface Tag {
                String name();
            }
            """;

    private static final String TAG_A_SOURCE = """
            package impl;

            public final class TagA implements demo.Tag {
                public String name() {
                    return "A";
                }
            }
            """;

    private static final String TAG_B_SOURCE = """
            package impl;

            public final class TagB implements demo.Tag {
                public String name() {
                    return "B";
                }
            }
            """;

    private static final String BOOT_MAIN_SOURCE = """
            package demo;

            import java.util.ServiceLoader;

            public final class BootMain {
                public static void main(String[] args) {
                    StringBuilder text = new StringBuilder();
                    for (Tag tag : ServiceLoader.load(Tag.class)) {
                        text.append(tag.name());
                    }
                    System.out.println("tags=" + text);
                }
            }
            """;

    @TempDir
    Path work;

    @Test
    void ordinaryLibraryJarRunsWithShieldLauncher() throws Exception {
        Path app = compilePlainApp(work.resolve("library"));
        Path library = work.resolve("library/library.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarFile source = new JarFile(app.toFile());
             JarOutputStream out = new JarOutputStream(Files.newOutputStream(library), manifest)) {
            var entries = source.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory() || entry.getName().equalsIgnoreCase("META-INF/MANIFEST.MF")) {
                    continue;
                }
                byte[] data;
                try (InputStream in = source.getInputStream(entry)) {
                    data = in.readAllBytes();
                }
                putEntry(out, entry.getName(), data);
            }
        }
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("library-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(library)
                .withKeyFile(key)
                .withAppId("lib-app")
                .withPortable()
                .withObscureStrings(true)
                .pack(output);

        assertEquals("jar", result.handler(), "没有 Main-Class 的普通库 jar 也必须支持");
        Run run = runJar(output, "demo.App");
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|calc=32"), run.output());

        // 直接通过 ShieldLauncher 入口（-cp 方式）同样可运行
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        ProcessBuilder builder = new ProcessBuilder(java.toString(), "-cp", output.toString(),
                "com.chua.shield.support.runtime.ShieldLauncher", "demo.App");
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String launcherOutput = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), launcherOutput);
        assertTrue(launcherOutput.contains("secret=TOP-SECRET-88|calc=32"), launcherOutput);

        // 库 jar + 重命名加固：必须显式指定主类（重命名后主类名由清单携带）
        Path hardened = work.resolve("library-hardened.jar");
        ShieldOptions.Result hardenedResult = ShieldProtector.of(library)
                .withKeyFile(key)
                .withAppId("lib-app")
                .withPortable()
                .withDefaultHardening()
                .withMainClass("demo.App")
                .pack(hardened);
        assertEquals(2, hardenedResult.renamedClasses());
        Run hardenedRun = runJar(hardened);
        assertEquals(0, hardenedRun.exitCode(), hardenedRun.output());
        assertTrue(hardenedRun.output().contains("secret=TOP-SECRET-88|calc=32"), hardenedRun.output());

        // 重命名启用却没给主类时必须打包期报错，避免运行期不知道主类
        ShieldException error = assertThrows(ShieldException.class, () ->
                ShieldProtector.of(library)
                        .withKeyFile(key)
                        .withAppId("lib-app")
                        .withPortable()
                        .withDefaultHardening()
                        .pack(work.resolve("bad-library.jar")));
        assertTrue(error.getMessage().contains("主类"), error.getMessage());
    }

    @Test
    void chainedHardeningRenamesHidesAndRuns() throws Exception {
        Path app = compilePlainApp(work.resolve("plain"));
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("hardened.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("demo-app")
                .withPortable()
                .withDefaultHardening()
                .pack(output);

        assertEquals("jar", result.handler());
        assertEquals(2, result.renamedClasses(), "Secret 与 Calc 必须被重命名，主类保持原名");
        assertTrue(result.encryptedClasses() >= 3);
        assertEquals("java", result.keyProvider());

        byte[] jarBytes = Files.readAllBytes(output);
        assertFalse(contains(jarBytes, "TOP-SECRET-88"), "字符串常量必须加密");
        assertFalse(contains(jarBytes, "secret="), "业务字符串必须加密");
        try (JarFile jar = new JarFile(output.toFile())) {
            assertNull(jar.getEntry("demo/Secret.class"), "被重命名的类不能以原路径出现");
            assertNull(jar.getEntry("demo/Calc.class"), "被重命名的类不能以原路径出现");
            assertNull(jar.getEntry("demo/App.class"), "主类也必须加密，不能以明文 class 存在");
            assertNotNull(jar.getEntry(ShieldFormat.LICENSE_ENTRY));
        }

        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|calc=32"), run.output());
    }

    @Test
    void vmpVirtualizesMethodAndInterpretsCorrectly() throws Exception {
        Path app = compilePlainApp(work.resolve("vmp"));
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("vmp.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("demo-app")
                .withPortable()
                .withObscureStrings(true)
                .withVmpRule("demo.Calc#compute")
                .pack(output);

        assertEquals(1, result.vmpMethods(), "必须恰好抽取 1 个 VMP 方法");
        try (JarFile jar = new JarFile(output.toFile())) {
            long vmEntries = jar.stream()
                    .filter(entry -> entry.getName().startsWith("META-INF/shield/r/"))
                    .count();
            assertTrue(vmEntries > 0, "VM 程序必须作为加密资源存在");
        }

        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|calc=32"), run.output());
    }

    @Test
    void vmpRejectsUnsupportedInvokeDynamic() throws Exception {
        Path dir = work.resolve("vmp-bad");
        Path src = writeSource(dir, "demo/Bad.java", """
                package demo;

                public final class Bad {
                    public static void main(String[] args) {
                        System.out.println(new Bad().text("x"));
                    }

                    public String text(String name) {
                        return "hi " + name;
                    }
                }
                """);
        Path app = jarOf(compile(dir, src), dir.resolve("bad.jar"), "demo.Bad");
        Path key = writeKey(work.resolve("key.txt"));

        ShieldException error = assertThrows(ShieldException.class, () ->
                ShieldProtector.of(app)
                        .withKeyFile(key)
                        .withAppId("demo-app")
                        .withPortable()
                        .withVmpRule("demo.Bad#text")
                        .pack(work.resolve("bad-shield.jar")));
        assertTrue(error.getMessage().contains("invokedynamic"), error.getMessage());
    }

    @Test
    void nativeKeyHolderRunsFromJarExtraction() throws Exception {
        Path helperDir = Path.of("src/main/native/bin/win-x64");
        Assumptions.assumeTrue(Files.isRegularFile(helperDir.resolve("shield-keyholder.exe")),
                "未构建原生 shield-keyholder.exe");
        Path app = compilePlainApp(work.resolve("native"));
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("native.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("demo-app")
                .withPortable()
                .withObscureStrings(true)
                .withNativeKey()
                .withKeyHelper(helperDir.resolve("shield-keyholder.exe").toAbsolutePath().toString())
                .pack(output);

        assertEquals("native", result.keyProvider());
        try (JarFile jar = new JarFile(output.toFile())) {
            Manifest manifest = jar.getManifest();
            assertEquals("native", manifest.getMainAttributes().getValue(ShieldFormat.ATTR_KEY_PROVIDER));
            assertNotNull(manifest.getMainAttributes().getValue(ShieldFormat.ATTR_KEY_HELPER));
            assertNotNull(jar.getEntry("META-INF/shield/helper/shield-keyholder.exe"));
            assertTrue(jar.stream().anyMatch(e -> e.getName().endsWith(".dll")
                    || e.getName().contains("libcrypto")), "原生依赖必须随包携带");
        }

        // 输出目录没有 helper 文件，运行时从 jar 内释放到临时目录再拉起
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|calc=32"), run.output());
    }

    @Test
    void nativeKeyHolderMissingFailsClosed() throws Exception {
        Path app = compilePlainApp(work.resolve("native-missing"));
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("native-missing.jar");

        ShieldException error = assertThrows(ShieldException.class, () ->
                ShieldProtector.of(app)
                        .withKeyFile(key)
                        .withAppId("demo-app")
                        .withPortable()
                        .withNativeKey()
                        .withKeyHelper("C:/definitely/not/exists/shield-keyholder.exe")
                        .pack(output));
        assertTrue(error.getMessage().contains("shield-keyholder"), error.getMessage());
        assertTrue(!java.nio.file.Files.exists(output), "打包失败不应留下半成品");
    }

    @Test
    void currentMachineFingerprintIsExposedAndBindable() throws Exception {
        String fingerprint = ShieldProtector.currentMachineFingerprint();
        assertEquals(fingerprint, com.chua.shield.support.machine.MachineFingerprint.label());
        assertEquals(fingerprint, com.chua.shield.support.machine.MachineFingerprint.current());
        assertTrue(fingerprint.matches("[0-9a-f]{64}"), fingerprint);

        Path app = compilePlainApp(work.resolve("bound"));
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("bound.jar");

        // 显式拿本机指纹做绑定，打包后必须在当前机器运行成功
        ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("demo-app")
                .withBinding(fingerprint)
                .pack(output);
        Run ok = runJar(output);
        assertEquals(0, ok.exitCode(), ok.output());
        assertTrue(ok.output().contains("secret=TOP-SECRET-88|calc=32"), ok.output());

        // 绑到别的机器后拒绝运行，错误提示里带出当前机器指纹便于对照
        Path wrong = work.resolve("wrong.jar");
        ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("demo-app")
                .withBinding("0".repeat(64))
                .pack(wrong);
        Run rejected = runJar(wrong);
        assertTrue(rejected.exitCode() != 0, rejected.output());
        assertTrue(rejected.output().contains("machine fingerprint mismatch"), rejected.output());
        assertTrue(rejected.output().contains(fingerprint), rejected.output());
    }

    @Test
    void springBootServicesAreMergedAcrossNestedJars() throws Exception {
        Path dir = work.resolve("boot-services");
        Path tag = writeSource(dir, "demo/Tag.java", BOOT_TAG_SOURCE);
        Path tagA = writeSource(dir, "impl/TagA.java", TAG_A_SOURCE);
        Path tagB = writeSource(dir, "impl/TagB.java", TAG_B_SOURCE);
        Path main = writeSource(dir, "demo/BootMain.java", BOOT_MAIN_SOURCE);

        Path classes = compile(dir, tag, tagA, tagB, main);

        Path jarA = dir.resolve("BOOT-INF/lib/tag-a.jar");
        Path jarB = dir.resolve("BOOT-INF/lib/tag-b.jar");
        Files.createDirectories(jarA.getParent());
        writeJar(jarA, null, "META-INF/services/demo.Tag", "impl.TagA\n",
                "impl/TagA.class", Files.readAllBytes(classes.resolve("impl/TagA.class")));
        writeJar(jarB, null, "META-INF/services/demo.Tag", "impl.TagB\n",
                "impl/TagB.class", Files.readAllBytes(classes.resolve("impl/TagB.class")));

        Path app = dir.resolve("boot.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS,
                "org.springframework.boot.loader.launch.JarLauncher");
        manifest.getMainAttributes().put(new Attributes.Name("Start-Class"), "demo.BootMain");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(app), manifest)) {
            putEntry(out, "BOOT-INF/classes/demo/Tag.class",
                    Files.readAllBytes(classes.resolve("demo/Tag.class")));
            putEntry(out, "BOOT-INF/classes/demo/BootMain.class",
                    Files.readAllBytes(classes.resolve("demo/BootMain.class")));
            putEntry(out, "BOOT-INF/lib/tag-a.jar", Files.readAllBytes(jarA));
            putEntry(out, "BOOT-INF/lib/tag-b.jar", Files.readAllBytes(jarB));
        }

        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("boot-services-shield.jar");
        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("demo-app")
                .withPortable()
                .pack(output);

        assertEquals("spring-boot", result.handler());
        try (JarFile jar = new JarFile(output.toFile())) {
            byte[] services = readEntry(jar, "META-INF/services/demo.Tag");
            assertNotNull(services, "合并后的 services 文件必须保持明文可读");
            String text = new String(services, StandardCharsets.UTF_8);
            assertTrue(text.contains("impl.TagA"), text);
            assertTrue(text.contains("impl.TagB"), text);
        }
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("tags=AB"), run.output());
    }

    private Path compilePlainApp(Path dir) throws IOException {
        Path app = writeSource(dir, "demo/App.java", APP_SOURCE);
        Path secret = writeSource(dir, "demo/Secret.java", SECRET_SOURCE);
        Path calc = writeSource(dir, "demo/Calc.java", CALC_SOURCE);
        Path classes = compile(dir, app, secret, calc);
        return jarOf(classes, dir.resolve("app.jar"), "demo.App");
    }

    private Path writeKey(Path file) {
        LicenseKeyFiles.write(file, LicenseKeyFiles.generate());
        return file;
    }

    private Path writeSource(Path dir, String relative, String content) throws IOException {
        Path file = dir.resolve("src").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private Path compile(Path dir, Path... sources) throws IOException {
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        List<String> args = new ArrayList<>();
        args.add("-d");
        args.add(classes.toString());
        for (Path source : sources) {
            args.add(source.toString());
        }
        int exit = ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new));
        assertEquals(0, exit, "fixture 编译失败");
        return classes;
    }

    private Path jarOf(Path classes, Path jar, String mainClass) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, mainClass);
        Files.createDirectories(jar.getParent());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest);
             var paths = Files.walk(classes)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String name = classes.relativize(path).toString().replace('\\', '/');
                putEntry(out, name, Files.readAllBytes(path));
            }
        }
        return jar;
    }

    private void writeJar(Path jar, Manifest manifest, Object... nameAndContent) throws IOException {
        Manifest actual = manifest;
        if (actual == null) {
            actual = new Manifest();
            actual.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), actual)) {
            for (int i = 0; i + 1 < nameAndContent.length; i += 2) {
                Object content = nameAndContent[i + 1];
                byte[] data = content instanceof byte[] bytes
                        ? bytes : content.toString().getBytes(StandardCharsets.UTF_8);
                putEntry(out, nameAndContent[i].toString(), data);
            }
        }
    }

    private static void putEntry(JarOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
    }

    private static byte[] readEntry(JarFile jar, String name) throws IOException {
        var entry = jar.getJarEntry(name);
        if (entry == null) {
            return null;
        }
        try (InputStream in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private Run runJar(Path jar, String... args) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        List<String> command = new ArrayList<>();
        command.add(java.toString());
        command.add("-jar");
        command.add(jar.toString());
        for (String arg : args) {
            command.add(arg);
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(jar.toAbsolutePath().getParent().toFile());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(process.waitFor(), output);
    }

    private static boolean contains(byte[] haystack, String needle) {
        byte[] pattern = needle.getBytes(StandardCharsets.UTF_8);
        outer:
        for (int i = 0; i + pattern.length <= haystack.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (haystack[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private record Run(int exitCode, String output) {
    }
}
