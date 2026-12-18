package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseKeyFiles;
import com.chua.shield.support.machine.MachineFingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端：编译一个真实可执行 jar → 打包保护 → 用 {@code java -jar} 启动，
 * 断言「业务输出正确 + 明文不落盘 + 换机被拒 + 篡改被拒」。
 */
class JarShieldPackagerTest {

    private static final String APP_SOURCE = """
            package demo;

            import java.io.InputStream;
            import java.nio.charset.StandardCharsets;

            public final class Hello {
                public static void main(String[] args) throws Exception {
                    System.out.println("token=" + token() + "-" + (1 + 2));
                    try (InputStream in = Hello.class.getResourceAsStream("/conf/app.properties")) {
                        System.out.println(new String(in.readAllBytes(), StandardCharsets.UTF_8).trim());
                    }
                }

                private static String token() {
                    return "S3CR3T-TOKEN";
                }
            }
            """;

    @TempDir
    Path work;

    @org.junit.jupiter.api.BeforeEach
    void enableDebug() {
        System.setProperty("shield.debug", "true");
    }

    @Test
    void protectedJarRunsAndHidesPlaintext() throws Exception {
        Path app = buildApp(work.resolve("app"));
        Path keyFile = writeKey(work.resolve("shield-key.txt"));
        Path output = work.resolve("app-shield.jar");

        ShieldOptions.Result result = JarShieldPackager.pack(app, output,
                options(keyFile, MachineFingerprint.label()));

        assertTrue(result.encryptedClasses() > 0, "业务类必须被加密");
        assertTrue(result.encryptedResources() > 0, "资源必须被加密");
        assertTrue(result.plaintextClasses() > 0, "引导类必须保持明文，否则无法启动");

        byte[] jarBytes = Files.readAllBytes(output);
        assertFalse(contains(jarBytes, "S3CR3T-TOKEN"), "字符串常量不能以明文落盘");
        assertFalse(contains(jarBytes, "PLAINTEXT-42"), "资源内容不能以明文落盘");
        assertFalse(contains(jarBytes, "token="), "业务字符串不能以明文落盘");

        try (JarFile zip = new JarFile(output.toFile())) {
            assertNull(zip.getEntry("demo/Hello.class"), "原始类路径不能保留");
            assertNotNull(zip.getEntry("com/chua/shield/support/runtime/ShieldBootstrap.class"));
            assertNotNull(zip.getEntry(ShieldFormat.LICENSE_ENTRY));
            assertNotNull(zip.getEntry(ShieldFormat.KEY_ENTRY));
            Manifest manifest = zip.getManifest();
            assertEquals(ShieldFormat.BOOTSTRAP_CLASS,
                    manifest.getMainAttributes().getValue(Attributes.Name.MAIN_CLASS));
            assertEquals("demo.Hello", manifest.getMainAttributes().getValue(ShieldFormat.ATTR_MAIN));
            assertEquals("demo-app", manifest.getMainAttributes().getValue(ShieldFormat.ATTR_APP_ID));
        }

        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("token=S3CR3T-TOKEN-3"), run.output());
        assertTrue(run.output().contains("secret.value=PLAINTEXT-42"), run.output());
    }

    @Test
    void otherMachineIsRejected() throws Exception {
        Path app = buildApp(work.resolve("app"));
        Path keyFile = writeKey(work.resolve("shield-key.txt"));
        Path output = work.resolve("bound.jar");

        JarShieldPackager.pack(app, output, options(keyFile, "0".repeat(64)));

        Run run = runJar(output);
        assertNotEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("machine fingerprint mismatch"), run.output());
    }

    @Test
    void portableJarRunsAnywhere() throws Exception {
        Path app = buildApp(work.resolve("app"));
        Path keyFile = writeKey(work.resolve("shield-key.txt"));
        Path output = work.resolve("portable.jar");

        ShieldOptions.Result result = JarShieldPackager.pack(app, output, options(keyFile, null));

        assertEquals(MachineFingerprint.PORTABLE, result.binding());
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("token=S3CR3T-TOKEN-3"), run.output());
    }

    @Test
    void tamperedLicenseIsRejected() throws Exception {
        Path app = buildApp(work.resolve("app"));
        Path keyFile = writeKey(work.resolve("shield-key.txt"));
        Path output = work.resolve("app-shield.jar");
        JarShieldPackager.pack(app, output, options(keyFile, null));

        byte[] license;
        try (JarFile zip = new JarFile(output.toFile())) {
            license = ShieldFormat.readEntry(zip, ShieldFormat.LICENSE_ENTRY);
        }
        assertNotNull(license);
        license[license.length - 1] ^= 0x01;
        Path tampered = replaceEntry(output, ShieldFormat.LICENSE_ENTRY, license);

        Run run = runJar(tampered);
        assertNotEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("license"), run.output());
    }

    @Test
    void jarWithoutMainClassIsRejected() throws Exception {
        Path jar = work.resolve("no-main.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            out.putNextEntry(new ZipEntry("demo/Hello.class"));
            out.write(new byte[]{1, 2, 3});
            out.closeEntry();
        }
        Path keyFile = writeKey(work.resolve("shield-key.txt"));

        ShieldException error = assertThrows(ShieldException.class,
                () -> JarShieldPackager.pack(jar, work.resolve("out.jar"), options(keyFile, null)));
        assertTrue(error.getMessage().contains("Main-Class"));
    }

    @Test
    void multiReleaseJarIsRejected() throws Exception {
        Path jar = work.resolve("mr.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.Hello");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            out.putNextEntry(new ZipEntry("META-INF/versions/9/demo/Hello.class"));
            out.write(new byte[]{1, 2, 3});
            out.closeEntry();
        }
        Path keyFile = writeKey(work.resolve("shield-key.txt"));

        ShieldException error = assertThrows(ShieldException.class,
                () -> JarShieldPackager.pack(jar, work.resolve("out.jar"), options(keyFile, null)));
        assertTrue(error.getMessage().contains("multi-release"));
    }

    private ShieldOptions options(Path keyFile, String binding) {
        return ShieldOptions.builder()
                .appId("demo-app")
                .keyFile(keyFile)
                .binding(binding)
                .obscureStrings(true)
                .padding(2)
                .build();
    }

    private Path writeKey(Path file) {
        LicenseKeyFiles.write(file, LicenseKeyFiles.generate());
        return file;
    }

    private Path buildApp(Path dir) throws IOException {
        Path source = dir.resolve("demo/Hello.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, APP_SOURCE, StandardCharsets.UTF_8);

        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        int exit = ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString());
        assertEquals(0, exit, "fixture 编译失败");

        Path resource = classes.resolve("conf/app.properties");
        Files.createDirectories(resource.getParent());
        Files.writeString(resource, "secret.value=PLAINTEXT-42\n", StandardCharsets.UTF_8);

        Path jar = dir.resolve("app.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.Hello");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest);
             var paths = Files.walk(classes)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String name = classes.relativize(path).toString().replace('\\', '/');
                out.putNextEntry(new ZipEntry(name));
                out.write(Files.readAllBytes(path));
                out.closeEntry();
            }
        }
        return jar;
    }

    private Run runJar(Path jar) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        ProcessBuilder builder = new ProcessBuilder(java.toString(), "-Dshield.debug=true", "-jar", jar.toString());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(process.waitFor(), output);
    }

    private Path replaceEntry(Path jar, String target, byte[] replacement) throws IOException {
        Path copy = jar.resolveSibling("tampered.jar");
        try (ZipFile zip = new ZipFile(jar.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(copy))) {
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
        return copy;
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
