package com.chua.shield.support.examples;

import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseKeyFiles;
import com.chua.shield.support.machine.MachineFingerprint;
import com.chua.shield.support.pack.JarShieldPackager;
import com.chua.shield.support.pack.ShieldOptions;
import com.chua.shield.support.pack.ShieldProtector;
import com.chua.shield.support.spi.ShieldProcessors;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 使用示例：每个用例演示一种典型用法，可直接照抄到业务工程测试里。
 *
 * <ul>
 *   <li>例 1：获取当前电脑指纹（编程入口）</li>
 *   <li>例 2：链式初始化 + 全量加固打包普通可执行 jar 并验证运行</li>
 *   <li>例 3：一机一包（绑定当前机器 / 换机拒绝）</li>
 *   <li>例 4：普通库 jar（无 Main-Class）启动器模式</li>
 *   <li>例 5：VMP 虚拟化指定方法</li>
 *   <li>例 6：Spring Boot fat jar 资源加密后仍可通过 URL 读取</li>
 *   <li>例 7：原生密钥进程持钥（shield-keyholder）</li>
 *   <li>例 8：SPI 根据文件内容自动选择归档处理器（detect）</li>
 *   <li>例 9：篡改许可证被拒绝</li>
 * </ul>
 */
class ShieldUsageExamplesTest {

    private static final String APP_SOURCE = """
            package demo;

            import java.io.InputStream;
            import java.nio.charset.StandardCharsets;

            public final class App {
                public static void main(String[] args) throws Exception {
                    System.out.println("secret=" + Secret.value() + "|sum=" + new Calc().compute(5));
                    try (InputStream in = App.class.getResourceAsStream("/conf/app.properties")) {
                        System.out.println(new String(in.readAllBytes(), StandardCharsets.UTF_8).trim());
                    }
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
                public int compute(int n) {
                    int sum = 0;
                    for (int i = 0; i < n; i++) {
                        sum += i;
                    }
                    return sum;
                }
            }
            """;

    private static final String BOOT_SOURCE = """
            package demo;

            import java.io.InputStream;
            import java.net.URL;
            import java.nio.charset.StandardCharsets;

            public final class BootMain {
                public static void main(String[] args) throws Exception {
                    ClassLoader cl = Thread.currentThread().getContextClassLoader();
                    URL url = cl.getResource("static/index.html");
                    System.out.println("staticUrl=" + (url != null ? url.getProtocol() : "null"));
                    try (InputStream in = cl.getResourceAsStream("static/index.html")) {
                        System.out.println("static=" + new String(in.readAllBytes(), StandardCharsets.UTF_8).trim());
                    }
                }
            }
            """;

    @TempDir
    Path work;

    /** 例 1：获取当前电脑指纹（64 位十六进制），用于后续 withBinding / --binding。 */
    @Test
    void example01_getCurrentMachineFingerprint() {
        String fingerprint = ShieldProtector.currentMachineFingerprint();
        assertEquals(fingerprint, MachineFingerprint.label());
        assertEquals(fingerprint, MachineFingerprint.current());
        assertTrue(fingerprint.matches("[0-9a-f]{64}"), fingerprint);
        // 命令行等价：java -jar utils-support-shield-starter-<ver>-cli.jar fingerprint
    }

    /** 例 2：链式初始化 + 全量加固打包普通可执行 jar，并真实 java -jar 验证。 */
    @Test
    void example02_chainPackHardenedRunnableJar() throws Exception {
        Path app = buildPlainApp(work.resolve("example02"));
        Path key = writeKey(work.resolve("example02/key.txt"));
        Path output = work.resolve("example02/app-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("example-app")
                .withPortable()
                .withDefaultHardening()
                .pack(output);

        assertEquals("jar", result.handler());
        assertTrue(result.encryptedClasses() >= 3);
        assertFalse(contains(Files.readAllBytes(output), "TOP-SECRET-88"), "字符串必须加密");
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|sum=10"), run.output());
        assertTrue(run.output().contains("demo.value=EX-42"), run.output());
    }

    /** 例 3：一机一包——绑定当前机器可运行，绑定其它机器被拒绝。 */
    @Test
    void example03_bindToCurrentMachineAndRejectOtherMachine() throws Exception {
        Path app = buildPlainApp(work.resolve("example03"));
        Path key = writeKey(work.resolve("example03/key.txt"));

        Path bound = work.resolve("example03/bound.jar");
        ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("example-app")
                .withCurrentMachine()
                .pack(bound);
        assertEquals(0, runJar(bound).exitCode());

        Path other = work.resolve("example03/other-machine.jar");
        ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("example-app")
                .withBinding("0".repeat(64))
                .pack(other);
        Run rejected = runJar(other);
        assertTrue(rejected.exitCode() != 0);
        assertTrue(rejected.output().contains("machine fingerprint mismatch"), rejected.output());
    }

    /** 例 4：普通库 jar（无 Main-Class）用启动器模式指定主类运行。 */
    @Test
    void example04_libraryJarWithLauncher() throws Exception {
        Path app = buildPlainApp(work.resolve("example04"));
        Path library = work.resolve("example04/library.jar");
        stripMainClass(app, library);
        Path key = writeKey(work.resolve("example04/key.txt"));
        Path output = work.resolve("example04/library-shield.jar");

        ShieldProtector.of(library)
                .withKeyFile(key)
                .withAppId("example-lib")
                .withPortable()
                .withObscureStrings(true)
                .pack(output);

        Run run = runJar(output, "demo.App");
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|sum=10"), run.output());
    }

    /** 例 5：VMP 虚拟化指定方法，方法体变自定义指令流由 ShieldVm 解释执行。 */
    @Test
    void example05_vmpVirtualizedMethod() throws Exception {
        Path app = buildPlainApp(work.resolve("example05"));
        Path key = writeKey(work.resolve("example05/key.txt"));
        Path output = work.resolve("example05/vmp.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("example-vmp")
                .withPortable()
                .withObscureStrings(true)
                .withVmpRule("demo.Calc#compute")
                .pack(output);

        assertEquals(1, result.vmpMethods());
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("sum=10"), run.output());
    }

    /** 例 6：Spring Boot fat jar 资源加密后，ClassLoader.getResource/getResourceAsStream 仍可读取。 */
    @Test
    void example06_springBootEncryptedResourcesReadable() throws Exception {
        Path bootJar = buildBootJar(work.resolve("example06"));
        Path key = writeKey(work.resolve("example06/key.txt"));
        Path output = work.resolve("example06/boot-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(bootJar)
                .withKeyFile(key)
                .withAppId("example-boot")
                .withPortable()
                .pack(output);

        assertEquals("spring-boot", result.handler());
        assertFalse(contains(Files.readAllBytes(output), "STATIC-SECRET-66"), "静态资源必须加密");
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("staticUrl=file"), run.output());
        assertTrue(run.output().contains("static=STATIC-SECRET-66"), run.output());
    }

    /** 例 7：原生密钥进程持钥（主密钥在 shield-keyholder.exe 进程内，JVM 堆不驻留）。 */
    @Test
    void example07_nativeKeyHolder() throws Exception {
        Path helper = Path.of("src/main/native/bin/win-x64/shield-keyholder.exe");
        Assumptions.assumeTrue(Files.isRegularFile(helper), "未构建原生 shield-keyholder.exe");
        Path app = buildPlainApp(work.resolve("example07"));
        Path key = writeKey(work.resolve("example07/key.txt"));
        Path output = work.resolve("example07/native.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("example-native")
                .withPortable()
                .withNativeKey()
                .withKeyHelper(helper.toAbsolutePath().toString())
                .pack(output);

        assertEquals("native", result.keyProvider());
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|sum=10"), run.output());
    }

    /** 例 8：SPI 根据输入文件内容自动切换归档处理器。 */
    @Test
    void example08_detectArchiveHandlerByFileContent() throws Exception {
        Path plain = buildPlainApp(work.resolve("example08/plain"));
        assertEquals("jar", ShieldProcessors.detect(plain));

        Path boot = buildBootJar(work.resolve("example08/boot"));
        assertEquals("spring-boot", ShieldProcessors.detect(boot));

        Path classes = work.resolve("example08/plain/classes");
        assertEquals("directory", ShieldProcessors.detect(classes));

        Path war = work.resolve("example08/demo.war");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(war))) {
            out.putNextEntry(new ZipEntry("WEB-INF/classes/demo/App.class"));
            out.write(Files.readAllBytes(classes.resolve("demo/App.class")));
            out.closeEntry();
        }
        assertEquals("war", ShieldProcessors.detect(war));
    }

    /** 例 9：篡改许可证后启动被拒绝（Ed25519 验签失败）。 */
    @Test
    void example09_tamperedLicenseIsRejected() throws Exception {
        Path app = buildPlainApp(work.resolve("example09"));
        Path key = writeKey(work.resolve("example09/key.txt"));
        Path output = work.resolve("example09/app-shield.jar");
        ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("example-app")
                .withPortable()
                .pack(output);

        byte[] license;
        try (JarFile jar = new JarFile(output.toFile())) {
            license = readEntry(jar, ShieldFormat.LICENSE_ENTRY);
        }
        assertNotNull(license);
        license[license.length - 1] ^= 0x01;
        Path tampered = replaceEntry(output, ShieldFormat.LICENSE_ENTRY, license, work.resolve("example09/tampered.jar"));

        Run run = runJar(tampered);
        assertTrue(run.exitCode() != 0);
        assertTrue(run.output().contains("license"), run.output());
    }

    // ---------- 以下为测试夹具工具方法 ----------

    private Path buildPlainApp(Path dir) throws Exception {
        Path app = writeSource(dir, "demo/App.java", APP_SOURCE);
        Path secret = writeSource(dir, "demo/Secret.java", SECRET_SOURCE);
        Path calc = writeSource(dir, "demo/Calc.java", CALC_SOURCE);
        Path classes = compile(dir, app, secret, calc);
        Path resource = classes.resolve("conf/app.properties");
        Files.createDirectories(resource.getParent());
        Files.writeString(resource, "demo.value=EX-42\n", StandardCharsets.UTF_8);
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.App");
        Path jar = dir.resolve("app.jar");
        writeJar(jar, manifest, classes);
        return jar;
    }

    private Path buildBootJar(Path dir) throws Exception {
        Path source = writeSource(dir, "demo/BootMain.java", BOOT_SOURCE);
        Path classes = compile(dir, source);
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS,
                "org.springframework.boot.loader.launch.JarLauncher");
        manifest.getMainAttributes().put(new Attributes.Name("Start-Class"), "demo.BootMain");
        Path jar = dir.resolve("boot.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            put(out, "BOOT-INF/classes/demo/BootMain.class",
                    Files.readAllBytes(classes.resolve("demo/BootMain.class")));
            put(out, "BOOT-INF/classes/static/index.html",
                    "STATIC-SECRET-66".getBytes(StandardCharsets.UTF_8));
        }
        return jar;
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
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)),
                "fixture 编译失败");
        return classes;
    }

    private Path writeKey(Path file) {
        LicenseKeyFiles.write(file, LicenseKeyFiles.generate());
        return file;
    }

    private void writeJar(Path jar, Manifest manifest, Path classes) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest);
             var paths = Files.walk(classes)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                put(out, classes.relativize(path).toString().replace('\\', '/'), Files.readAllBytes(path));
            }
        }
    }

    private void stripMainClass(Path sourceJar, Path targetJar) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarFile source = new JarFile(sourceJar.toFile());
             JarOutputStream out = new JarOutputStream(Files.newOutputStream(targetJar), manifest)) {
            Enumeration<? extends ZipEntry> entries = source.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || entry.getName().equalsIgnoreCase("META-INF/MANIFEST.MF")) {
                    continue;
                }
                try (InputStream in = source.getInputStream(entry)) {
                    put(out, entry.getName(), in.readAllBytes());
                }
            }
        }
    }

    private static void put(JarOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
    }

    private byte[] readEntry(JarFile jar, String name) throws IOException {
        ZipEntry entry = jar.getEntry(name);
        if (entry == null) {
            return null;
        }
        try (InputStream in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private Path replaceEntry(Path jar, String target, byte[] replacement, Path outFile) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(outFile))) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                byte[] data;
                if (entry.getName().equals(target)) {
                    data = replacement;
                } else {
                    try (InputStream in = zip.getInputStream(entry)) {
                        data = in.readAllBytes();
                    }
                }
                out.putNextEntry(new ZipEntry(entry.getName()));
                out.write(data);
                out.closeEntry();
            }
        }
        return outFile;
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
        String output;
        try (InputStream in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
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
