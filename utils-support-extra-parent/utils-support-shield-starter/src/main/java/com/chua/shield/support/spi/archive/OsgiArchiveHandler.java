package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldArchiveHandler;

/**
 * OSGi bundle 处理器：识别清单 {@code Bundle-SymbolicName} 或 {@code OSGI-INF/} 条目。
 *
 * <p>展平后按普通 jar 加密；OSGi 容器会用自己的 BundleClassLoader 读 jar 里的明文类，
 * 因此本模块的逐类加密仅在「启动器模式」（{@code java -jar}）下生效；要放进 OSGi 容器运行需容器侧
 * 配合自定义类加载器/WeavingHook，当前不提供。</p>
 */
@Spi(value = "osgi", order = 150)
public final class OsgiArchiveHandler implements ShieldArchiveHandler {

    @Override
    public String name() {
        return "osgi";
    }

    @Override
    public int order() {
        return 150;
    }

    @Override
    public boolean supports(ArchiveSource source) {
        if (FlattenSupport.manifestValue(source, "Bundle-SymbolicName") != null) {
            return true;
        }
        for (String name : source.entryNames()) {
            if (name.startsWith("OSGI-INF/")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ArchivePlan plan(ArchiveSource source) {
        String realMain = FlattenSupport.manifestValue(source, "Main-Class");
        return FlattenSupport.flatten(source, realMain, FlattenSupport.Options.plain());
    }
}
