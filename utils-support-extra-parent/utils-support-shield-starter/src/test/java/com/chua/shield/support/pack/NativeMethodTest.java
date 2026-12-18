package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.license.LicenseKeyFiles;
import com.chua.shield.support.nativeimage.NativeCompiler;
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
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原生方法编译（部分代码转 DLL/SO）：方法体编译成 C → 本机 DLL/SO 加密入库，class 中只留调用桩；
 * 运行时由 {@code ShieldNative} 通过 Foreign Function &amp; Memory 调用。
 */
class NativeMethodTest {

    private static final String APP_SOURCE = """
            package demo;

            public final class NativeApp {
                public static void main(String[] args) {
                    System.out.println("native=" + NativeCalc.compute(5) + "|mix=" + NativeCalc.mix(10L, 3));
                }
            }
            """;

    private static final String CALC_SOURCE = """
            package demo;

            public final class NativeCalc {
                public static int compute(int n) {
                    int sum = 0;
                    for (int i = 0; i < n; i++) {
                        if ((i & 1) == 0) {
                            sum += i;
                        } else {
                            sum += 1;
                        }
                    }
                    return sum;
                }

                public static long mix(long a, int b) {
                    long x = a * b + (a >> 1) - (b << 2);
                    return x > 0 ? x : -x;
                }
            }
            """;

    private static final String BAD_SOURCE = """
            package demo;

            public final class BadNative {
                public static int bad(int x) {
                    return x + String.valueOf(x).length();
                }

                public int instanceMethod(int x) {
                    return x + 1;
                }
            }
            """;

    @TempDir
    Path work;

    @Test
    void staticMethodsCompileToNativeLibraryAndRun() throws Exception {
        Assumptions.assumeTrue(NativeCompiler.isAvailable(), "未找到 C 编译器（gcc/clang/cc），跳过 native 方法测试");
        Path app = buildApp(work.resolve("app"));
        Path key = work.resolve("key.txt");
        LicenseKeyFiles.write(key, LicenseKeyFiles.generate());
        Path output = work.resolve("app-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("native-method-app")
                .withPortable()
                .withObscureStrings(true)
                .withNativeRule("demo.NativeCalc#compute")
                .withNativeRule("demo.NativeCalc#mix")
                .pack(output);

        assertEquals(2, result.nativeMethods(), "两个 static 方法都应编译为原生库");
        byte[] jarBytes = Files.readAllBytes(output);
        assertFalse(contains(jarBytes, "demo.NativeCalc"), "方法体与原类名不能明文出现在 jar");

        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("native=8|mix=23"), run.output());
    }

    @Test
    void unsupportedNativeMethodFailsClosed() throws Exception {
        Assumptions.assumeTrue(NativeCompiler.isAvailable(), "未找到 C 编译器（gcc/clang/cc），跳过 native 方法测试");
        Path dir = work.resolve("bad");
        Path source = dir.resolve("src/demo/BadNative.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, BAD_SOURCE, StandardCharsets.UTF_8);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString()));
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.NativeApp");
        Path app = dir.resolve("bad.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(app), manifest)) {
            out.putNextEntry(new ZipEntry("demo/BadNative.class"));
            out.write(Files.readAllBytes(classes.resolve("demo/BadNative.class")));
            out.closeEntry();
        }
        Path key = work.resolve("bad-key.txt");
        LicenseKeyFiles.write(key, LicenseKeyFiles.generate());

        ShieldException callError = assertThrows(ShieldException.class, () ->
                ShieldProtector.of(app)
                        .withKeyFile(key)
                        .withAppId("bad-app")
                        .withPortable()
                        .withNativeRule("demo.BadNative#bad")
                        .pack(work.resolve("bad-shield.jar")));
        assertTrue(callError.getMessage().contains("native 方法编译不支持"), callError.getMessage());

        ShieldException instanceError = assertThrows(ShieldException.class, () ->
                ShieldProtector.of(app)
                        .withKeyFile(key)
                        .withAppId("bad-app")
                        .withPortable()
                        .withNativeRule("demo.BadNative#instanceMethod")
                        .pack(work.resolve("bad-shield2.jar")));
        assertTrue(instanceError.getMessage().contains("static"), instanceError.getMessage());
    }

    private Path buildApp(Path dir) throws IOException {
        Path app = dir.resolve("src/demo/NativeApp.java");
        Path calc = dir.resolve("src/demo/NativeCalc.java");
        Files.createDirectories(app.getParent());
        Files.writeString(app, APP_SOURCE, StandardCharsets.UTF_8);
        Files.writeString(calc, CALC_SOURCE, StandardCharsets.UTF_8);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), app.toString(), calc.toString()), "fixture 编译失败");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.NativeApp");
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
