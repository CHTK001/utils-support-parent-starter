package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.format.ShieldFormat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * 受保护 jar 的入口：{@code java -jar app-shield.jar} 会先落到这里。
 *
 * <p>职责固定为四步：校验许可证与机器指纹 → 安装字符串密钥 → 建立解密类加载器 →
 * 反射调用真实主类的 {@code main}。</p>
 *
 * <p>普通 jar / 库 jar（清单没有真实主类或打包时未指定主类）走启动器模式：
 * {@code java -jar app-shield.jar <主类全名> [参数...]}（等价于
 * {@code java -cp app-shield.jar com.chua.shield.support.runtime.ShieldLauncher <主类全名> [参数...]}）。</p>
 */
public final class ShieldBootstrap {

    private static final int EXIT_SHIELD_ERROR = 3;
    private static final int EXIT_BOOT_ERROR = 4;
    private static final int EXIT_USAGE = 2;

    private ShieldBootstrap() {
    }

    public static void main(String[] args) throws Throwable {
        Path jar = locateJar();
        String realMain;
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            Manifest manifest = jarFile.getManifest();
            if (manifest == null) {
                throw new ShieldException("受保护程序缺少 MANIFEST（manifest is missing）");
            }
            realMain = manifest.getMainAttributes().getValue(ShieldFormat.ATTR_MAIN);
        } catch (ShieldException e) {
            throw e;
        } catch (Exception e) {
            throw new ShieldException("读取受保护程序失败：" + jar, e);
        }
        if (realMain == null || realMain.isBlank()) {
            // 启动器模式：第一个参数就是主类
            if (args.length == 0) {
                System.err.println("[shield] 用法: java -jar " + jar.getFileName() + " <主类全名> [参数...]");
                System.exit(EXIT_USAGE);
                return;
            }
            String mainClass = args[0];
            String[] rest = new String[args.length - 1];
            System.arraycopy(args, 1, rest, 0, rest.length);
            runJar(jar, mainClass, rest);
            return;
        }
        runJar(jar, realMain, args);
    }

    /**
     * 在指定 jar 内打开保护上下文并调用主类。
     */
    public static void runJar(Path jar, String mainClass, String[] args) throws Throwable {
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
            try (ShieldGuard guard = ShieldGuard.open(jar)) {
                ShieldStrings.install(guard.provider());
                try (ShieldClassLoader loader = new ShieldClassLoader(
                        jar, classPath.toArray(URL[]::new), ClassLoader.getSystemClassLoader(), guard)) {
                    Thread.currentThread().setContextClassLoader(loader);
                    Class<?> target = Class.forName(mainClass, true, loader);
                    Method main = target.getMethod("main", String[].class);
                    main.invoke(null, (Object) args);
                }
            }
        } catch (ShieldException e) {
            System.err.println("[shield] " + e.getMessage());
            System.exit(EXIT_SHIELD_ERROR);
        } catch (InvocationTargetException e) {
            throw e.getCause() == null ? e : e.getCause();
        } catch (Throwable e) {
            System.err.println("[shield] 启动失败：" + e);
            System.exit(EXIT_BOOT_ERROR);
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
