package com.chua.datalake.support.lookup;

import com.chua.common.support.osgi.OsgiLauncher;
import com.chua.common.support.osgi.OsgiLauncherHolder;

import java.util.Collections;
import java.util.List;

/**
 * 基于 OSGi 服务注册表的查找。
 *
 * <p>每次调用都读当前注册视图，因此 bundle 安装/卸载后重新 {@code refresh()}
 * 即可看到新实例；已卸载实例的停止由 {@code CollectorManager} 负责。</p>
 *
 * <p>OSGi bundle 必须 {@code Import-Package: com.chua.datalake.support.spi.collection}
 * （或 {@code DynamicImport-Package: *}），否则类身份不一致会查不到服务。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class OsgiServiceLookup implements ServiceLookup {

    /**
     * OSGi 启动器，可为 null（未启用 OSGi）。
     */
    private final OsgiLauncher launcher;

    /**
     * 构造查找器。
     *
     * @param launcher OSGi 启动器，可为 null
     */
    public OsgiServiceLookup(OsgiLauncher launcher) {
        this.launcher = launcher;
    }

    /**
     * 使用全局 OSGi 启动器。
     *
     * @return 查找器
     */
    public static OsgiServiceLookup global() {
        return new OsgiServiceLookup(OsgiLauncherHolder.getInstance());
    }

    @Override
    public <T> List<T> getServices(Class<T> type) {
        if (launcher == null || !launcher.isActive()) {
            return Collections.emptyList();
        }
        List<T> services = launcher.getServices(type);
        return services == null || services.isEmpty() ? Collections.emptyList() : List.copyOf(services);
    }
}
