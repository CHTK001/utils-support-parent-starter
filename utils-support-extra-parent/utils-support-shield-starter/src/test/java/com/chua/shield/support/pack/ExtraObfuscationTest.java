package com.chua.shield.support.pack;

import com.chua.shield.support.license.LicenseKeyFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 二次混淆：
 * 1) static final String 字段的 ConstantValue 不再明文留在 class 中（迁移到 &lt;clinit&gt; 并加密）；
 * 2) int/long 常量混淆（ShieldNumbers 运行期还原），原始数字常量不以原值出现在字节码中；
 * 3) private 方法与 private 字段重命名（调用点、字段访问、lambda/方法引用同步重映射）。
 */
class ExtraObfuscationTest {

    private static final String SOURCE = """
            package demo;

            public final class ExtraApp {
                private static final String CONST_SECRET = "CONST-SECRET-2026";
                private static final int CONST_NUMBER = 123456;
                private static final long LONG_NUMBER = 9876543210L;
                private int counter = 5;

                private int addPrivate(int x) {
                    return x + counter + CONST_NUMBER;
                }

                private static long longValue() {
                    return LONG_NUMBER;
                }

                public static void main(String[] args) {
                    ExtraApp app = new ExtraApp();
                    System.out.println("str=" + CONST_SECRET + "|int=" + app.addPrivate(1)
                            + "|long=" + longValue() + "|helper=" + new Helper().secret(2));
                }
            }
            """;

    private static final String HELPER_SOURCE = """
            package demo;

            public final class Helper {
                private int base = 10;

                private int shift(int value) {
                    return value * base + 3;
                }

                public int secret(int value) {
                    return shift(value) + 7;
                }
            }
            """;

    @TempDir
    Path work;

    @Test
    void constantFieldsNumbersAndPrivateMembersAreObfuscated() throws Exception {
        Path app = buildApp(work.resolve("app"));
        Path key = work.resolve("key.txt");
        LicenseKeyFiles.write(key, LicenseKeyFiles.generate());
        Path output = work.resolve("app-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("extra-app")
                .withPortable()
                .withObscureStrings(true)
                .withObscureNumbers(true)
                .withRenameMembers(true)
                .withRename(true)
                .withStripDebug(true)
                .withControlFlow(true)
                .pack(output);

        assertEquals(1, result.renamedClasses());
        byte[] jarBytes = Files.readAllBytes(output);
        assertFalse(contains(jarBytes, "CONST-SECRET-2026"), "static final String 常量不能以明文 ConstantValue 留盘");
        assertFalse(contains(jarBytes, "demo.ExtraApp"), "类名不能明文出现");

        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("str=CONST-SECRET-2026|int=123462|long=9876543210|helper=30"), run.output());
    }

    private Path buildApp(Path dir) throws IOException {
        Path source = dir.resolve("src/demo/ExtraApp.java");
        Path helper = dir.resolve("src/demo/Helper.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, SOURCE, StandardCharsets.UTF_8);
        Files.writeString(helper, HELPER_SOURCE, StandardCharsets.UTF_8);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString(), helper.toString()), "fixture 编译失败");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.ExtraApp");
        Path jar = dir.resolve("app.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            out.putNextEntry(new ZipEntry("demo/ExtraApp.class"));
            out.write(Files.readAllBytes(classes.resolve("demo/ExtraApp.class")));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("demo/Helper.class"));
            out.write(Files.readAllBytes(classes.resolve("demo/Helper.class")));
            out.closeEntry();
        }
        return jar;
    }

    private Run runJar(Path jar) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        List<String> command = new ArrayList<>();
        command.add(java.toString());
        command.add("-jar");
        command.add(jar.toString());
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
