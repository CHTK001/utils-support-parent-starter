package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.ShieldException;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

import java.util.jar.Attributes;

/**
 * Quarkus 可执行包处理器：支持 flat uber-jar（含生成主类），识别 fast-jar 解包布局并明确拒绝
 * （fast-jar 由 Quarkus 自有类加载器从 {@code lib/}/{@code app/} 目录读取，无法与逐类加密兼容；
 * 请改用 {@code quarkus.package.jar.type=uber-jar} 产出单 jar）。
 */
@Spi(value = "quarkus", order = 190)
public final class QuarkusArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "quarkus";
    }

    @Override
    public int order() {
        return 190;
    }

    @Override
    public boolean supports(ArchiveSource source) {
        for (String name : source.entryNames()) {
            if (name.startsWith("META-INF/quarkus") || name.startsWith("io/quarkus/")
                    || name.equals("quarkus-run.jar")) {
                return true;
            }
        }
        if (source.manifest() != null) {
            for (Object key : source.manifest().getMainAttributes().keySet()) {
                if (key.toString().startsWith("Quarkus-")) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public ArchivePlan plan(ArchiveSource source) {
        if (isFastJar(source)) {
            throw new ShieldException("Quarkus fast-jar 布局由 Quarkus 自有类加载器按目录读取，无法与逐类加密兼容；"
                    + "请使用 quarkus.package.jar.type=uber-jar 产出单 jar 后再打包");
        }
        String realMain = FlattenSupport.manifestValue(source, "Main-Class");
        if (realMain == null && source.entryNames().contains("io/quarkus/runner/GeneratedMain.class")) {
            realMain = "io.quarkus.runner.GeneratedMain";
        }
        return FlattenSupport.flatten(source, realMain, FlattenSupport.Options.plain());
    }

    private static boolean isFastJar(ArchiveSource source) {
        boolean hasAppJar = source.entryNames().stream().anyMatch(n -> n.startsWith("app/") && n.endsWith(".jar"));
        boolean hasLibJar = source.entryNames().stream().anyMatch(n -> n.startsWith("lib/") && n.endsWith(".jar"));
        return source.entryNames().contains("quarkus-run.jar") || (hasAppJar && hasLibJar);
    }
}
