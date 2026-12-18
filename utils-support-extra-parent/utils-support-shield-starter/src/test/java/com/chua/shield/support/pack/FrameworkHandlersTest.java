package com.chua.shield.support.pack;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.license.LicenseKeyFiles;
import com.chua.shield.support.spi.ShieldProcessors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 多框架/多输入形态自动切换 SPI 处理器：WAR、解包目录、Micronaut、Vert.x、Quarkus uber、OSGi。
 */
class FrameworkHandlersTest {

    private static final String FW_SOURCE = """
            package demo;

            public final class Fw {
                public static void main(String[] args) {
                    System.out.println("fw=OK-" + (1 + 2));
                }
            }
            """;

    @TempDir
    Path work;

    @Test
    void warLayoutIsDetectedAndRunsWithMainClassOverride() throws Exception {
        Path classes = compile(work.resolve("war"));
        Path war = work.resolve("demo.war");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("WEB-INF/classes/demo/Fw.class", Files.readAllBytes(classes.resolve("demo/Fw.class")));
        entries.put("WEB-INF/web.xml", "<web-app/>".getBytes(StandardCharsets.UTF_8));
        writeJar(war, null, entries);

        assertEquals("war", ShieldProcessors.detect(war));
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("war-shield.jar");
        ShieldOptions.Result result = ShieldProtector.of(war)
                .withKeyFile(key)
                .withAppId("war-app")
                .withPortable()
                .withMainClass("demo.Fw")
                .pack(output);

        assertEquals("war", result.handler());
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("fw=OK-3"), run.output());
    }

    @Test
    void explodedDirectoryInputIsDetectedAndPacked() throws Exception {
        Path classes = compile(work.resolve("dir"));
        assertEquals("directory", ShieldProcessors.detect(classes));
        Path key = writeKey(work.resolve("key.txt"));
        Path output = work.resolve("dir-shield.jar");

        ShieldOptions.Result result = ShieldProtector.of(classes)
                .withKeyFile(key)
                .withAppId("dir-app")
                .withPortable()
                .withMainClass("demo.Fw")
                .pack(output);

        assertEquals("directory", result.handler());
        Run run = runJar(output);
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("fw=OK-3"), run.output());

        // 不指定主类时由启动器参数提供
        Path launcherJar = work.resolve("dir-launcher.jar");
        ShieldProtector.of(classes)
                .withKeyFile(key)
                .withAppId("dir-app")
                .withPortable()
                .pack(launcherJar);
        Run launcherRun = runJar(launcherJar, "demo.Fw");
        assertEquals(0, launcherRun.exitCode(), launcherRun.output());
        assertTrue(launcherRun.output().contains("fw=OK-3"), launcherRun.output());
    }

    @Test
    void frameworkMarkersSwitchArchiveHandlerAndStillRun() throws Exception {
        Path classes = compile(work.resolve("frameworks"));
        Path key = writeKey(work.resolve("key.txt"));
        Map<String, Map<String, byte[]>> markers = new LinkedHashMap<>();
        markers.put("micronaut", Map.of("META-INF/micronaut/demo.marker", new byte[]{1}));
        markers.put("vertx", Map.of("io/vertx/version.properties", "4".getBytes(StandardCharsets.UTF_8)));
        markers.put("quarkus", Map.of("META-INF/quarkus-extension.properties",
                "x=1".getBytes(StandardCharsets.UTF_8)));
        markers.put("osgi", Map.of("OSGI-INF/bundle.info", "bundle".getBytes(StandardCharsets.UTF_8)));

        for (Map.Entry<String, Map<String, byte[]>> item : markers.entrySet()) {
            String expected = item.getKey();
            Path input = work.resolve(expected + ".jar");
            Map<String, byte[]> entries = new LinkedHashMap<>(item.getValue());
            entries.put("demo/Fw.class", Files.readAllBytes(classes.resolve("demo/Fw.class")));
            Manifest manifest = new Manifest();
            manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
            manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.Fw");
            if ("osgi".equals(expected)) {
                manifest.getMainAttributes().put(new Attributes.Name("Bundle-SymbolicName"), "demo.bundle");
            }
            writeJar(input, manifest, entries);

            assertEquals(expected, ShieldProcessors.detect(input), "按文件内容自动切换处理器：" + expected);
            Path output = work.resolve(expected + "-shield.jar");
            ShieldOptions.Result result = ShieldProtector.of(input)
                    .withKeyFile(key)
                    .withAppId(expected + "-app")
                    .withPortable()
                    .pack(output);
            assertEquals(expected, result.handler());
            Run run = runJar(output);
            assertEquals(0, run.exitCode(), expected + " 运行失败: " + run.output());
            assertTrue(run.output().contains("fw=OK-3"), run.output());
        }
    }

    @Test
    void quarkusFastJarIsRejectedWithActionableMessage() throws Exception {
        Path input = work.resolve("quarkus-fast.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(input))) {
            out.putNextEntry(new ZipEntry("quarkus-run.jar"));
            out.write(new byte[]{1, 2, 3});
            out.closeEntry();
            out.putNextEntry(new ZipEntry("META-INF/quarkus-extension.properties"));
            out.write("x=1".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertEquals("quarkus", ShieldProcessors.detect(input));
        Path key = writeKey(work.resolve("key.txt"));

        ShieldException error = assertThrows(ShieldException.class, () ->
                ShieldProtector.of(input)
                        .withKeyFile(key)
                        .withAppId("quarkus-app")
                        .withPortable()
                        .pack(work.resolve("q.jar")));
        assertTrue(error.getMessage().contains("fast-jar"), error.getMessage());
    }

    private Path compile(Path dir) throws IOException {
        Path source = dir.resolve("src/demo/Fw.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, FW_SOURCE, StandardCharsets.UTF_8);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        int exit = ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString());
        assertEquals(0, exit, "fixture 编译失败");
        return classes;
    }

    private Path writeKey(Path file) {
        LicenseKeyFiles.write(file, LicenseKeyFiles.generate());
        return file;
    }

    private void writeJar(Path jar, Manifest manifest, Map<String, byte[]> entries) throws IOException {
        Manifest actual = manifest;
        if (actual == null) {
            actual = new Manifest();
            actual.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        }
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), actual)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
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
        String output;
        try (InputStream in = process.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        return new Run(process.waitFor(), output);
    }

    private record Run(int exitCode, String output) {
    }
}
