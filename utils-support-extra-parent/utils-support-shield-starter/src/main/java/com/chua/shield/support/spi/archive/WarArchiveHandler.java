package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

import java.util.Locale;

/**
 * WAR 包处理器：{@code WEB-INF/classes/**} 提到根、{@code WEB-INF/lib/*.jar} 解包展平并合并
 * {@code META-INF/services/*}；主类取清单 {@code Main-Class}/{@code Start-Class}，通常需配合
 * {@code --main} 指定入口后以可执行 jar 方式运行。
 */
@Spi(value = "war", order = 160)
public final class WarArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "war";
    }

    @Override
    public int order() {
        return 160;
    }

    @Override
    public boolean supports(ArchiveSource source) {
        if (source.fileName().toLowerCase(Locale.ROOT).endsWith(".war")) {
            return true;
        }
        for (String name : source.entryNames()) {
            if (name.startsWith("WEB-INF/classes/") || name.startsWith("WEB-INF/lib/")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ArchivePlan plan(ArchiveSource source) {
        String realMain = FlattenSupport.manifestValue(source, "Start-Class", "Main-Class");
        return FlattenSupport.flatten(source, realMain,
                new FlattenSupport.Options(false, true, false, true, false));
    }
}
