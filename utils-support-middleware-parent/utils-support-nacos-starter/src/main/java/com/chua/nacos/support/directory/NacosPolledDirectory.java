package com.chua.nacos.support.directory;

import com.chua.common.support.config.center.ConfigCenterSetting;
import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.PolledDirectorySupport;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.nacos.support.config.NacosConfigCenter;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Nacos 配置变更的 PolledDirectory 适配器。
 *
 * <p>Nacos 没有公开的全量配置目录枚举，因此构造参数必须指定一个 dataId；可用环境属性覆盖 group、
 * address、namespace、username 与 password。底层使用 Nacos 长轮询/gRPC listener，{@code upgrade()} 无需主动拉取。</p>
 */
@Spi("nacos")
public final class NacosPolledDirectory implements PolledDirectory {

    private static final String DEFAULT_GROUP = "DEFAULT_GROUP";
    private final String dataId;
    private final PolledDirectorySupport support = new PolledDirectorySupport("NacosPolledDirectory");
    private final AtomicBoolean closed = new AtomicBoolean();
    private NacosConfigCenter center;
    private DirectoryPollerEnvironment environment;
    private String group = DEFAULT_GROUP;

    /**
     * @param dataId 已知 Nacos 配置 dataId
     */
    public NacosPolledDirectory(String dataId) {
        if (dataId == null || dataId.isBlank()) {
            throw new IllegalArgumentException("Nacos dataId 不能为空");
        }
        this.dataId = dataId;
    }

    @Override
    public boolean isDelegatedOperatingSystem() {
        return true;
    }

    @Override
    public boolean isRunning() {
        return support.isRunning();
    }

    @Override
    public void addListener(PolledListener listener) {
        support.addListener(listener);
    }

    @Override
    public void start(DirectoryPollerEnvironment environment, DirectoryPollerExecutor executor) {
        if (!support.markRunning()) {
            return;
        }
        if (closed.get()) {
            support.markStopped();
            throw new IllegalStateException("Nacos PolledDirectory 已关闭，需创建新实例后重启");
        }
        this.environment = environment;
        try {
            String actualGroup = property("group", DEFAULT_GROUP);
            group = actualGroup;
            String address = property("address", "127.0.0.1:8848");
            ConfigCenterSetting setting = ConfigCenterSetting.builder()
                    .address(address)
                    .profile(property("namespace", property("profile", null)))
                    .username(property("username", null))
                    .password(property("password", null))
                    .build();
            if (address == null || address.isBlank()) {
                throw new IllegalArgumentException("Nacos address 不能为空");
            }
            center = new NacosConfigCenter(setting);
            center.start();
            AtomicBoolean initialized = new AtomicBoolean();
            String initial = center.listenRaw(dataId, actualGroup, (content, old) -> {
                if (!initialized.get()) {
                    return;
                }
                fireChange(actualGroup, old, content);
            });
            if (initial != null) {
                fireChange(actualGroup, null, initial);
            }
            initialized.set(true);
        } catch (RuntimeException e) {
            support.markStopped();
            close();
            throw e;
        }
    }

    private void fireChange(String actualGroup, String old, String content) {
        WatcherEvent event = content == null ? WatcherEvent.DELETE
                : (old == null ? WatcherEvent.CREATE : WatcherEvent.MODIFY);
        if (environment != null && !environment.hasEvent(event)) {
            return;
        }
        support.fire(EventObserver.builder()
                .currentPath("nacos://" + actualGroup)
                .triggerFile(dataId)
                .source(content)
                .eventType(event)
                .build());
    }

    @Override
    public void upgrade() {
        // Nacos listener 已经由客户端负责长轮询；此处故意不重复拉取。
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        support.markStopped();
        if (center != null) {
            try {
                center.close();
            } catch (Exception e) {
                throw new IllegalStateException("关闭 Nacos 配置监听失败: " + dataId, e);
            } finally {
                center = null;
            }
        }
    }

    private String property(String key, String defaultValue) {
        return environment == null ? defaultValue : environment.getProperty(key, defaultValue);
    }
}
