package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.ShieldException;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

/**
 * Spring Boot 可执行 fat jar 处理器：{@code BOOT-INF/classes/**} 提到根、{@code BOOT-INF/lib/*.jar}
 * 解包展平并合并 {@code META-INF/services/*}，真实主类取清单 {@code Start-Class}（可为空）。
 */
@Spi(value = "spring-boot", order = 200)
public final class SpringBootArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "spring-boot";
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public boolean supports(ArchiveSource source) {
        if (FlattenSupport.manifestValue(source, "Start-Class") != null) {
            return true;
        }
        for (String name : source.entryNames()) {
            if (name.startsWith("BOOT-INF/classes/") || name.startsWith("BOOT-INF/lib/")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ArchivePlan plan(ArchiveSource source) {
        String realMain = FlattenSupport.manifestValue(source, "Start-Class");
        if (realMain == null) {
            realMain = FlattenSupport.manifestValue(source, "Main-Class");
        }
        if (realMain != null && realMain.startsWith("org.springframework.boot.loader")) {
            throw new ShieldException("Spring Boot jar 缺少 Start-Class，无法确定真实入口");
        }
        return FlattenSupport.flatten(source, realMain, FlattenSupport.Options.bootInfWithServices());
    }
}
