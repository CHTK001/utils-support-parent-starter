package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

/**
 * 解包目录处理器：输入为 Gradle/Maven 输出目录、解包后的运行目录等，按目录内文件自动打包保护；
 * 主类取 {@code META-INF/MANIFEST.MF} 的 {@code Main-Class}，没有时用 {@code --main} 或启动器参数指定。
 */
@Spi(value = "directory", order = 5)
public final class DirectoryArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "directory";
    }

    @Override
    public int order() {
        return 5;
    }

    @Override
    public boolean supports(ArchiveSource source) {
        return source.directory();
    }

    @Override
    public ArchivePlan plan(ArchiveSource source) {
        String realMain = FlattenSupport.manifestValue(source, "Start-Class", "Main-Class");
        return FlattenSupport.flatten(source, realMain, FlattenSupport.Options.plain());
    }
}
