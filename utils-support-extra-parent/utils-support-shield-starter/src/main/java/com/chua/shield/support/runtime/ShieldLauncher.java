package com.chua.shield.support.runtime;

import java.nio.file.Path;
import java.util.List;

/**
 * 启动器模式入口：用于普通运行 jar / 库 jar（没有 Main-Class）以及需要从受保护 jar 里
 * 指定主类的场景。
 *
 * <pre>
 * java -cp app-shield.jar com.chua.shield.support.runtime.ShieldLauncher &lt;主类全名&gt; [参数...]
 * java -jar app-shield.jar &lt;主类全名&gt; [参数...]     （jar 内无真实主类时由 ShieldBootstrap 转发）
 * </pre>
 */
public final class ShieldLauncher {

    private ShieldLauncher() {
    }

    public static void main(String[] args) throws Throwable {
        if (args.length == 0) {
            System.err.println("[shield] 用法: java -cp <app-shield.jar> "
                    + ShieldLauncher.class.getName() + " <主类全名> [参数...]");
            System.err.println("        或: java -jar <app-shield.jar> <主类全名> [参数...]");
            System.exit(2);
            return;
        }
        Path jar = ShieldBootstrap.locateJarOf(ShieldLauncher.class);
        String[] rest = new String[args.length - 1];
        System.arraycopy(args, 1, rest, 0, rest.length);
        ShieldBootstrap.runJar(jar, args[0], rest);
    }
}
