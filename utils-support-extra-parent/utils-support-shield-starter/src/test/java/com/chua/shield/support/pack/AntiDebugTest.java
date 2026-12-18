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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 反调试/反 Attach：开启后启动会自动以 {@code -XX:+DisableAttachMechanism} 重启自身，
 * 并拒绝带 Agent/JMX 参数的 JVM。
 */
class AntiDebugTest {

    private static final String SOURCE = """
            package demo;

            import java.lang.management.ManagementFactory;

            public final class AntiDebugApp {
                public static void main(String[] args) {
                    boolean disabled = ManagementFactory.getRuntimeMXBean().getInputArguments()
                            .stream().anyMatch(a -> a.contains("DisableAttachMechanism"));
                    System.out.println("attachDisabled=" + disabled + "|argc=" + args.length);
                }
            }
            """;

    @TempDir
    Path work;

    @Test
    void antiDebugReexecsWithDisableAttachMechanism() throws Exception {
        Path app = buildApp(work.resolve("app"));
        Path key = work.resolve("key.txt");
        LicenseKeyFiles.write(key, LicenseKeyFiles.generate());
        Path output = work.resolve("app-shield.jar");

        ShieldProtector.of(app)
                .withKeyFile(key)
                .withAppId("anti-debug-app")
                .withPortable()
                .withAntiDebug(true)
                .pack(output);

        try (JarFile jar = new JarFile(output.toFile())) {
            assertNull(jar.getManifest().getMainAttributes().getValue(ShieldFormat.ATTR_ANTI_DEBUG),
                    "反调试开关不能明文写在清单（否则可改清单绕过），必须存加密 flags 条目");
            assertNotNull(jar.getEntry(ShieldFormat.FLAGS_ENTRY));
        }
        Run run = runJar(output, List.of("one", "two"));
        assertEquals(0, run.exitCode(), run.output());
        assertTrue(run.output().contains("attachDisabled=true|argc=2"), run.output());

        // 带 JMX/Agent 类调试参数时在重启前拒绝启动（退出码 3）
        Run rejected = runJarWithJvmArg(output, "-Dcom.sun.management.jmxremote");
        assertEquals(3, rejected.exitCode(), rejected.output());
        assertTrue(rejected.output().contains("[shield]"), rejected.output());
    }

    private Path buildApp(Path dir) throws IOException {
        Path source = dir.resolve("src/demo/AntiDebugApp.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, SOURCE, StandardCharsets.UTF_8);
        Path classes = dir.resolve("classes");
        Files.createDirectories(classes);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString()));
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "demo.AntiDebugApp");
        Path jar = dir.resolve("app.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            out.putNextEntry(new ZipEntry("demo/AntiDebugApp.class"));
            out.write(Files.readAllBytes(classes.resolve("demo/AntiDebugApp.class")));
            out.closeEntry();
        }
        return jar;
    }

    private Run runJar(Path jar, List<String> args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(javaBinary());
        command.add("-jar");
        command.add(jar.toString());
        command.addAll(args);
        return run(command, jar);
    }

    private Run runJarWithJvmArg(Path jar, String jvmArg) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(javaBinary());
        command.add(jvmArg);
        command.add("-jar");
        command.add(jar.toString());
        return run(command, jar);
    }

    private String javaBinary() {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    }

    private Run run(List<String> command, Path jar) throws Exception {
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
