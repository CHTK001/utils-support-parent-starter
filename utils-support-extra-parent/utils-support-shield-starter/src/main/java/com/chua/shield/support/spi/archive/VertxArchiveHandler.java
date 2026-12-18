package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

/**
 * Vert.x 可执行包处理器：识别 {@code io/vertx/} 类条目或 {@code io.vertx.*} 主类，展平可能的
 * {@code lib/*.jar} 嵌套依赖。
 */
@Spi(value = "vertx", order = 170)
public final class VertxArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "vertx";
    }

    @Override
    public int order() {
        return 170;
    }

    @Override
    public boolean supports(ArchiveSource source) {
        String main = FlattenSupport.manifestValue(source, "Main-Class");
        if (main != null && main.startsWith("io.vertx.")) {
            return true;
        }
        for (String name : source.entryNames()) {
            if (name.startsWith("io/vertx/") || name.startsWith("META-INF/vertx")) {
                return true;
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
