package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

/**
 * Micronaut 可执行包处理器：识别 {@code META-INF/micronaut/}、{@code io/micronaut/} 或
 * 清单 {@code Micronaut-*} 属性；shadow/uber jar 为根布局，顺带展平可能的嵌套 {@code lib/*.jar}。
 */
@Spi(value = "micronaut", order = 180)
public final class MicronautArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "micronaut";
    }

    @Override
    public int order() {
        return 180;
    }

    @Override
    public boolean supports(ArchiveSource source) {
        for (String name : source.entryNames()) {
            if (name.startsWith("META-INF/micronaut/") || name.startsWith("io/micronaut/")) {
                return true;
            }
        }
        if (source.manifest() != null) {
            for (Object key : source.manifest().getMainAttributes().keySet()) {
                if (key.toString().startsWith("Micronaut-")) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public ArchivePlan plan(ArchiveSource source) {
        String realMain = FlattenSupport.manifestValue(source, "Main-Class");
        return FlattenSupport.flatten(source, realMain,
                new FlattenSupport.Options(false, false, true, false, false));
    }
}
