package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.crypto.CryptoSupport;
import com.chua.shield.support.format.ShieldFormat;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * 受保护 jar 的入口：{@code java -jar app-shield.jar} 会先落到这里。
 *
 * <p>职责固定为四步：校验许可证与机器指纹 → 读取并解密真实主类 → 建立解密类加载器 →
 * 反射调用真实主类的 {@code main}。真实主类保存在加密条目 {@code META-INF/shield/main.bin}，
 * 清单里不出现任何业务类名。</p>
 *
 * <p>普通 jar / 库 jar（打包时未指定主类）走启动器模式：
 * {@code java -jar app-shield.jar <主类全名> [参数...]}（等价于
 * {@code java -cp app-shield.jar com.chua.shield.support.runtime.ShieldLauncher <主类全名> [参数...]}）。</p>
 */
public final class ShieldBootstrap {

    private static final int EXIT_SHIELD_ERROR = 3;
    private static final int EXIT_BOOT_ERROR = 4;
    private static final int EXIT_USAGE = 2;
    private static final String ANTI_DEBUG_FLAG = "-XX:+DisableAttachMechanism";
    private static final String ANTI_DEBUG_PROPERTY = "shield.antiDebugActive";

    private ShieldBootstrap() {
    }

    public static void main(String[] args) throws Throwable {
        Path jar = locateJar();
        try (ShieldGuard guard = ShieldGuard.open(jar)) {
            if (readAntiDebug(jar, guard)) {
                enforceAntiDebug(jar, List.of("-jar", jar.toString()), args, guard);
            }
            String mainClass = readRealMain(jar, guard);
            String[] effectiveArgs = args;
            if (mainClass == null || mainClass.isBlank()) {
                if (args.length == 0) {
                    System.err.println("[shield] 用法: java -jar " + jar.getFileName() + " <主类全名> [参数...]");
                    System.exit(EXIT_USAGE);
                    return;
                }
                mainClass = args[0];
                effectiveArgs = new String[args.length - 1];
                System.arraycopy(args, 1, effectiveArgs, 0, effectiveArgs.length);
            }
            runWithGuard(jar, guard, mainClass, effectiveArgs);
        } catch (ShieldException e) {
            System.err.println("[shield] " + e.getMessage());
            System.exit(EXIT_SHIELD_ERROR);
        }
    }

    /**
     * 在指定 jar 内打开保护上下文并调用主类（ShieldLauncher 使用）。
     */
    public static void runJar(Path jar, String mainClass, String[] args) throws Throwable {
        try (ShieldGuard guard = ShieldGuard.open(jar)) {
            if (readAntiDebug(jar, guard)) {
                enforceAntiDebug(jar,
                        List.of("-cp", jar.toString(), ShieldLauncher.class.getName(), mainClass), args, guard);
            }
            runWithGuard(jar, guard, mainClass, args);
        } catch (ShieldException e) {
            System.err.println("[shield] " + e.getMessage());
            System.exit(EXIT_SHIELD_ERROR);
        }
    }

    private static void runWithGuard(Path jar, ShieldGuard guard, String mainClass, String[] args) throws Throwable {
        List<URL> classPath;
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            Manifest manifest = jarFile.getManifest();
            if (manifest == null) {
                throw new ShieldException("受保护程序缺少 MANIFEST（manifest is missing）");
            }
            classPath = classPath(jar, manifest);
        } catch (ShieldException e) {
            throw e;
        } catch (Exception e) {
            throw new ShieldException("读取受保护程序失败：" + jar, e);
        }

        try {
            ShieldStrings.install(guard.provider());
            installNumbers(jar, guard);
            try (ShieldClassLoader loader = new ShieldClassLoader(
                    jar, classPath.toArray(URL[]::new), ClassLoader.getSystemClassLoader(), guard)) {
                Thread.currentThread().setContextClassLoader(loader);
                Class<?> target = Class.forName(mainClass, true, loader);
                Method main = target.getMethod("main", String[].class);
                main.invoke(null, (Object) args);
            }
        } catch (InvocationTargetException e) {
            throw e.getCause() == null ? e : e.getCause();
        } catch (Throwable e) {
            System.err.println("[shield] 启动失败：" + e);
            System.exit(EXIT_BOOT_ERROR);
        }
    }

    /**
     * 读取真实主类：优先解密 {@code META-INF/shield/main.bin}；兼容旧包读取清单 {@code Shield-Real-Main}。
     */
    private static String readRealMain(Path jar, ShieldGuard guard) throws IOException {
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            byte[] sealed = ShieldFormat.readEntry(jarFile, ShieldFormat.MAIN_ENTRY);
            if (sealed != null) {
                byte[] plain = guard.decrypt(ShieldFormat.MAIN_LABEL, sealed);
                try {
                    return new String(plain, StandardCharsets.UTF_8).trim();
                } finally {
                    CryptoSupport.zeroize(plain);
                }
            }
            Manifest manifest = jarFile.getManifest();
            if (manifest != null) {
                return manifest.getMainAttributes().getValue(ShieldFormat.ATTR_MAIN);
            }
            return null;
        }
    }

    /**
     * 反调试/反 Attach（开关来自加密标志条目 {@code META-INF/shield/flags.bin}，改明文清单无法绕过）：
     * 拒绝带 {@code -javaagent}/{@code -agentlib}/{@code -agentpath}/JDWP/JMX 参数的 JVM 及
     * {@code JAVA_TOOL_OPTIONS}/{@code JDK_JAVA_OPTIONS}/{@code _JAVA_OPTIONS} 注入；
     * 若当前 JVM 未禁用 Attach 机制，则以 {@code -XX:+DisableAttachMechanism} 重新拉起自身并透传退出码。
     */
    static void enforceAntiDebug(Path jar, List<String> invocationPrefix, String[] programArgs,
                                 ShieldGuard guard) throws Exception {
        List<String> jvmArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();
        for (String arg : jvmArgs) {
            if (isDebugAgentArgument(arg)) {
                System.err.println("[shield] 检测到调试/Agent 挂载参数，拒绝启动：" + arg);
                System.exit(EXIT_SHIELD_ERROR);
            }
        }
        for (String envName : new String[]{"JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"}) {
            String value = System.getenv(envName);
            if (value != null) {
                for (String part : value.trim().split("\\s+")) {
                    if (isDebugAgentArgument(part)) {
                        System.err.println("[shield] 检测到环境变量 " + envName + " 注入调试/Agent 参数，拒绝启动：" + part);
                        System.exit(EXIT_SHIELD_ERROR);
                    }
                }
            }
        }
        if ("true".equals(System.getProperty(ANTI_DEBUG_PROPERTY)) || jvmArgs.contains(ANTI_DEBUG_FLAG)) {
            return;
        }
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
        if (!Files.isExecutable(java)) {
            throw new ShieldException("无法定位 java 可执行文件以启用反 Attach 重启：" + java);
        }
        List<String> command = new ArrayList<>();
        command.add(java.toString());
        command.add(ANTI_DEBUG_FLAG);
        command.add("--enable-native-access=ALL-UNNAMED");
        command.add("-D" + ANTI_DEBUG_PROPERTY + "=true");
        command.addAll(invocationPrefix);
        for (String arg : programArgs) {
            command.add(arg);
        }
        guard.close();
        Process process = new ProcessBuilder(command).inheritIO().start();
        int exit = process.waitFor();
        System.exit(exit);
    }

    private static boolean isDebugAgentArgument(String arg) {
        String lower = arg.toLowerCase(Locale.ROOT);
        return lower.startsWith("-javaagent") || lower.startsWith("-agentlib")
                || lower.startsWith("-agentpath") || lower.contains("jdwp")
                || lower.equals("-xdebug") || lower.contains("jmxremote");
    }

    /**
     * 读取加密标志条目；缺失视为非法保护包（防止删条目绕过反调试）。
     */
    private static boolean readAntiDebug(Path jar, ShieldGuard guard) throws IOException {
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            byte[] sealed = ShieldFormat.readEntry(jarFile, ShieldFormat.FLAGS_ENTRY);
            if (sealed == null) {
                throw new ShieldException("保护包缺少元数据（flags missing）");
            }
            byte[] plain = guard.decrypt(ShieldFormat.FLAGS_LABEL, sealed);
            try {
                for (String line : new String(plain, StandardCharsets.UTF_8).split("\\R")) {
                    if (line.trim().equalsIgnoreCase("antiDebug=true")) {
                        return true;
                    }
                }
                return false;
            } finally {
                CryptoSupport.zeroize(plain);
            }
        }
    }

    /**
     * 安装数字常量密钥（包内 {@code META-INF/shield/num.bin}，加密存放）。
     */
    private static void installNumbers(Path jar, ShieldGuard guard) throws IOException {
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            byte[] sealed = ShieldFormat.readEntry(jarFile, ShieldFormat.NUMBER_ENTRY);
            if (sealed == null) {
                return;
            }
            byte[] key = guard.decrypt(ShieldFormat.NUMBER_LABEL, sealed);
            try {
                ShieldNumbers.install(key);
            } finally {
                CryptoSupport.zeroize(key);
            }
        }
    }

    static Path locateJar() {
        return locateJarOf(ShieldBootstrap.class);
    }

    static Path locateJarOf(Class<?> anchor) {
        try {
            URL location = anchor.getProtectionDomain().getCodeSource().getLocation();
            Path path = Path.of(location.toURI());
            if (Files.isDirectory(path)) {
                throw new ShieldException("引导类不在 jar 内，无法定位受保护程序：" + path);
            }
            return path;
        } catch (ShieldException e) {
            throw e;
        } catch (Exception e) {
            throw new ShieldException("无法定位受保护程序", e);
        }
    }

    /**
     * 受保护 jar 自身 + 清单 {@code Class-Path} 里存在的相对路径/绝对 URL。
     */
    private static List<URL> classPath(Path jar, Manifest manifest) {
        List<URL> urls = new ArrayList<>();
        try {
            urls.add(jar.toUri().toURL());
        } catch (Exception e) {
            throw new ShieldException("受保护 jar 路径非法：" + jar, e);
        }
        String classPath = manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
        if (classPath == null || classPath.isBlank()) {
            return urls;
        }
        Path base = jar.getParent();
        for (String part : classPath.trim().split("\\s+")) {
            try {
                URI uri = URI.create(part);
                if (uri.isAbsolute()) {
                    urls.add(uri.toURL());
                    continue;
                }
            } catch (Exception ignored) {
                // 不是绝对 URI，按相对路径处理
            }
            Path resolved = base == null ? Path.of(part) : base.resolve(part).normalize();
            if (Files.exists(resolved)) {
                try {
                    urls.add(resolved.toUri().toURL());
                } catch (Exception ignored) {
                    // 单个依赖解析失败不影响主流程，缺类时会在加载阶段报错
                }
            }
        }
        return urls;
    }
}
