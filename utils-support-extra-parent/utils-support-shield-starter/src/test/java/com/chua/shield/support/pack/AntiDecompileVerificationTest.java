package com.chua.shield.support.pack;

import com.chua.shield.support.format.ShieldFormat;
import com.chua.shield.support.license.LicenseKeyFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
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
 * 反编译验证（静态层）：
 * - jar 内不存在任何业务 .class 条目，只有 shield 运行时的纯 JDK 引导类；
 * - 所有 META-INF/shield/c/*.bin 条目用 ASM 读取全部失败（是 AES-GCM 密文而非 class 文件）；
 * - 业务字符串、资源内容、原始类名、真实主类名、源清单属性在 jar 字节里均不出现；
 * - 运行时 JVM 中业务类名是重命名后的 x/N（主类保持入口名）。
 */
class AntiDecompileVerificationTest {

    private static final String APP_SOURCE = """
            package demo;

            import java.io.InputStream;
            import java.nio.charset.StandardCharsets;

            public final class App {
                public static void main(String[] args) throws Exception {
                    System.out.println("secret=" + Secret.value() + "|sum=" + new Calc().compute(5)
                            + "|class=" + Secret.class.getName());
                    try (InputStream in = App.class.getResourceAsStream("/conf/secret.yml")) {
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

    @TempDir
    Path work;

    @Test
    void staticArtifactsCannotBeReadOrDecompiled() throws Exception {
        Path app = buildApp(work.resolve("app"));
        Path key = work.resolve("key.txt");
        LicenseKeyFiles.write(key, LicenseKeyFiles.generate());
        Path output = work.resolve("app-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("verify-app")
                .withPortable()
                .withDefaultHardening()
                .withVmpRule("demo.Calc#compute")
                .pack(output);

        assertEquals(1, result.vmpMethods());
        assertTrue(result.encryptedClasses() >= 2);
        assertTrue(result.encryptedResources() >= 1);

        byte[] jarBytes = Files.readAllBytes(output);
        // 1) 业务字符串 / 资源内容 / 原始类名 / 真实主类 / 源清单属性都不能明文出现
        for (String forbidden : List.of("TOP-SECRET-88", "RES-YML-77", "demo.Secret", "demo.Calc",
                "demo.App", "Shield-Real-Main", "Start-Class", "conf/secret.yml")) {
            assertFalse(contains(jarBytes, forbidden), "jar 明文泄露：" + forbidden);
        }

        int encryptedClassEntries = 0;
        int decryptableEntries = 0;
        int runtimePlaintextClasses = 0;
        try (JarFile jar = new JarFile(output.toFile())) {
            Manifest manifest = jar.getManifest();
            Attributes main = manifest.getMainAttributes();
            assertEquals(ShieldFormat.BOOTSTRAP_CLASS, main.getValue(Attributes.Name.MAIN_CLASS));
            assertNull(main.getValue(ShieldFormat.ATTR_MAIN));
            assertNull(main.getValue("Start-Class"));
            // 清单只允许白名单属性，框架元数据一律不保留
            Set<String> allowed = Set.of("Manifest-Version", "Main-Class", "Shield-App-Id",
                    "Shield-Format", "Shield-Key-Provider", "Shield-Key-Helper", "Class-Path");
            for (Object keyName : main.keySet()) {
                assertTrue(allowed.contains(keyName.toString()), "清单泄露多余属性：" + keyName);
            }
            assertNotNull(jar.getEntry(ShieldFormat.MAIN_ENTRY), "真实主类必须加密存放");
            assertNotNull(jar.getEntry(ShieldFormat.RESOURCE_INDEX_ENTRY), "加密资源索引必须存在");

            Enumeration<? extends ZipEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) {
                    continue;
                }
                if (name.endsWith(".class")) {
                    assertTrue(name.startsWith("com/chua/shield/support/"),
                            "jar 内不允许出现业务 .class 明文：" + name);
                    assertTrue(ShieldFormat.isPlaintextClass(name), "只允许运行时引导纯 JDK 类明文：" + name);
                    runtimePlaintextClasses++;
                }
                if (name.startsWith("META-INF/shield/c/")) {
                    encryptedClassEntries++;
                    byte[] cipher;
                    try (InputStream in = jar.getInputStream(entry)) {
                        cipher = in.readAllBytes();
                    }
                    assertFalse(ShieldProcessorsMagic.isClass(cipher), "加密条目必须是密文而非 class");
                    try {
                        new ClassReader(cipher);
                        decryptableEntries++;
                    } catch (RuntimeException expected) {
                        // 预期：AES-GCM 密文无法被 ASM/反编译器解析
                    }
                }
            }
        }
        assertEquals(result.encryptedClasses(), encryptedClassEntries);
        assertEquals(0, decryptableEntries, "所有加密类条目都必须无法被 ASM 解析");
        assertTrue(runtimePlaintextClasses > 0, "必须保留引导运行时类（纯 JDK，无业务代码）");
        assertThrows(RuntimeException.class, () -> new ClassReader(new byte[]{0x00, 0x01, 0x02, 0x03}));

        // 2) 运行验证：输出正确且运行时业务类名已重命名
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("secret=TOP-SECRET-88|sum=10"), run.output());
        assertTrue(run.output().contains("class=x."), "运行时业务类名应为重命名后的 x.N，实际：" + run.output());
        assertFalse(run.output().contains("demo.Secret"), run.output());
        assertTrue(run.output().contains("yml-secret: RES-YML-77"), run.output());
    }

    /** 避免依赖主代码内部类，直接用魔数判断。 */
    private static final class ShieldProcessorsMagic {
        static boolean isClass(byte[] data) {
            return data.length >= 4 && (data[0] & 0xFF) == 0xCA && (data[1] & 0xFF) == 0xFE
                    && (data[2] & 0xFF) == 0xBA && (data[3] & 0xFF) == 0xBE;
        }
    }

    private Path buildApp(Path dir) throws IOException {
        Path app = source(dir, "demo/App.java", APP_SOURCE);
        Path secret = source(dir, "demo/Secret.java", SECRET_SOURCE);
        Path calc = source(dir, "demo/Calc.java", CALC_SOURCE);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        List<String> args = new ArrayList<>();
        args.add("-d");
        args.add(classes.toString());
        args.add(app.toString());
        args.add(secret.toString());
        args.add(calc.toString());
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)));
        Path resource = classes.resolve("conf/secret.yml");
        Files.createDirectories(resource.getParent());
        Files.writeString(resource, "yml-secret: RES-YML-77\n", StandardCharsets.UTF_8);

        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.App");
        Path jar = dir.resolve("app.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest);
             var paths = Files.walk(classes)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                out.putNextEntry(new ZipEntry(classes.relativize(path).toString().replace('\\', '/')));
                out.write(Files.readAllBytes(path));
                out.closeEntry();
            }
        }
        return jar;
    }

    private Path source(Path dir, String relative, String content) throws IOException {
        Path file = dir.resolve("src").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private Run runJar(Path jar) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        ProcessBuilder builder = new ProcessBuilder(java.toString(), "-jar", jar.toString());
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
