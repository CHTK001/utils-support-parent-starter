package com.chua.shield.support.pack;

import com.chua.shield.support.format.ShieldFormat;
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
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spring Boot 资源分离场景：
 * 1) fat jar 中 static/conf 等资源加密后，ClassLoader.getResource/getResources/getResourceAsStream 仍可用；
 * 2) thin 布局（app.jar + lib/*.jar 分离）加密 app 类与资源、lib 保持独立并自动写入相对 Class-Path。
 */
class SpringBootSeparatedResourcesTest {

    private static final String RES_MAIN_SOURCE = """
            package demo;

            import java.io.InputStream;
            import java.net.URL;
            import java.nio.charset.StandardCharsets;

            public final class BootResMain {
                public static void main(String[] args) throws Exception {
                    ClassLoader cl = Thread.currentThread().getContextClassLoader();
                    URL url = cl.getResource("static/index.html");
                    System.out.println("url=" + (url != null ? url.getProtocol() : "null"));
                    URL dir = cl.getResource("static/");
                    System.out.println("dir=" + (dir != null));
                    try (InputStream in = cl.getResourceAsStream("static/index.html")) {
                        System.out.println("html=" + new String(in.readAllBytes(), StandardCharsets.UTF_8).trim());
                    }
                    URL cfg = cl.getResource("conf/app.properties");
                    System.out.println("cfg=" + (cfg != null));
                }
            }
            """;

    private static final String THIN_MAIN_SOURCE = """
            package demo;

            import helper.Util;

            public final class ThinMain {
                public static void main(String[] args) {
                    System.out.println("thin=" + Util.value());
                }
            }
            """;

    private static final String HELPER_SOURCE = """
            package helper;

            public final class Util {
                public static String value() {
                    return "LIB-OK-9";
                }
            }
            """;

    @TempDir
    Path work;

    @Test
    void encryptedSpringBootResourcesResolvableAsUrls() throws Exception {
        Path dir = work.resolve("boot-res");
        Path source = dir.resolve("src/demo/BootResMain.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, RES_MAIN_SOURCE, StandardCharsets.UTF_8);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString()), "fixture 编译失败");

        Path bootJar = dir.resolve("boot-res.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS,
                "org.springframework.boot.loader.launch.JarLauncher");
        manifest.getMainAttributes().put(new Attributes.Name("Start-Class"), "demo.BootResMain");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(bootJar), manifest)) {
            put(out, "BOOT-INF/classes/demo/BootResMain.class",
                    Files.readAllBytes(classes.resolve("demo/BootResMain.class")));
            put(out, "BOOT-INF/classes/static/index.html",
                    "STATIC-SECRET-55".getBytes(StandardCharsets.UTF_8));
            put(out, "BOOT-INF/classes/conf/app.properties",
                    "k=v\n".getBytes(StandardCharsets.UTF_8));
        }
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("boot-res-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(bootJar)
                .withKeyFile(key)
                .withAppId("boot-res-app")
                .withPortable()
                .pack(output);

        assertEquals("spring-boot", result.handler());
        assertTrue(result.encryptedResources() >= 2, "static 与 properties 资源都必须加密");
        byte[] jarBytes = Files.readAllBytes(output);
        assertFalse(contains(jarBytes, "STATIC-SECRET-55"), "静态资源不能明文落盘");

        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("url=file"), run.output());
        assertTrue(run.output().contains("dir=true"), run.output());
        assertTrue(run.output().contains("html=STATIC-SECRET-55"), run.output());
        assertTrue(run.output().contains("cfg=true"), run.output());
    }

    @Test
    void thinLayoutKeepsLibSeparatedAndRewritesClassPath() throws Exception {
        Path dir = work.resolve("thin");
        Path thinMain = dir.resolve("src/demo/ThinMain.java");
        Path helper = dir.resolve("src/helper/Util.java");
        Files.createDirectories(thinMain.getParent());
        Files.createDirectories(helper.getParent());
        Files.writeString(thinMain, THIN_MAIN_SOURCE, StandardCharsets.UTF_8);
        Files.writeString(helper, HELPER_SOURCE, StandardCharsets.UTF_8);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), thinMain.toString(), helper.toString()), "fixture 编译失败");

        // 依赖 lib/helper.jar 与 app.jar 分离
        Path libJar = dir.resolve("lib/helper.jar");
        Files.createDirectories(libJar.getParent());
        Manifest libManifest = new Manifest();
        libManifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(libJar), libManifest)) {
            put(out, "helper/Util.class", Files.readAllBytes(classes.resolve("helper/Util.class")));
        }

        Path appJar = dir.resolve("app.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS,
                "org.springframework.boot.loader.launch.JarLauncher");
        manifest.getMainAttributes().put(new Attributes.Name("Start-Class"), "demo.ThinMain");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(appJar), manifest)) {
            put(out, "demo/ThinMain.class", Files.readAllBytes(classes.resolve("demo/ThinMain.class")));
        }

        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("out/app-shield.jar");
        Files.createDirectories(output.getParent());
        ShieldOptions.Result result = ShieldProtector.of(appJar)
                .withKeyFile(key)
                .withAppId("thin-app")
                .withPortable()
                .pack(output);

        assertEquals("spring-boot", result.handler(), "Start-Class thin jar 必须走 Spring Boot 处理器");
        try (JarFile jar = new JarFile(output.toFile())) {
            String classPath = jar.getManifest().getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            assertNotNull(classPath, "thin 布局必须把分离的 lib 写进 Class-Path");
            assertTrue(classPath.contains("lib/helper.jar"), "Class-Path 应相对输出目录重写: " + classPath);
            assertTrue(classPath.startsWith("../"), "输出在其它目录时应使用相对路径: " + classPath);
            assertNull(jar.getEntry("helper/Util.class"), "lib 依赖必须保持分离，不并入受保护 jar");
            assertNotNull(jar.getEntry(ShieldFormat.MAIN_ENTRY), "真实主类必须加密存放");
            assertNull(jar.getManifest().getMainAttributes().getValue("Start-Class"),
                    "源清单 Start-Class 不能明文保留");
            assertFalse(jar.getManifest().getMainAttributes().getValue(Attributes.Name.MAIN_CLASS)
                    .contains("ThinMain"), "清单不能泄露真实主类");
        }
        byte[] jarBytes = Files.readAllBytes(output);
        assertFalse(contains(jarBytes, "LIB-OK-9"), "lib 依赖不应被复制进 jar");
        assertFalse(contains(jarBytes, "demo.ThinMain"), "真实主类名不能明文落盘");

        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("thin=LIB-OK-9"), run.output());
    }

    private Path writeKey(Path file) {
        LicenseKeyFiles.write(file, LicenseKeyFiles.generate());
        return file;
    }

    private static void put(JarOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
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
