package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

/**
 * 普通可执行/库 jar 处理器：任意 zip/jar，主类取清单 {@code Main-Class}（可为空，
 * 此时由运行时启动器接收 {@code java -jar app-shield.jar <主类>} 参数）。
 */
@Spi(value = "jar", order = 0)
public final class JarArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "jar";
    }

    @Override
    public boolean supports(ArchiveSource source) {
        return !source.directory();
    }

    @Override
    public ArchivePlan plan(ArchiveSource source) {
        String realMain = FlattenSupport.manifestValue(source, "Main-Class");
        return FlattenSupport.flatten(source, realMain, FlattenSupport.Options.plain());
    }
}
