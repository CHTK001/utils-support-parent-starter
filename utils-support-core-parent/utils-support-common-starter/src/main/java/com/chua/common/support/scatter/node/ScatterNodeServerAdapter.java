package com.chua.common.support.scatter.node;

import com.chua.common.support.scatter.ScatterSetting;

/**
 * {@link ScatterNodeServer} 适配器：把任意 {@code AutoCloseable} 传输（通常是
 * {@link com.chua.common.support.network.server.Server} 实现）桥接成节点服务端接口。
 *
 * @author CH
 * @since 4.0.0.51
 */
public class ScatterNodeServerAdapter implements ScatterNodeServer {

    private final AutoCloseable delegate;
    private final ScatterSetting setting;

    /**
     * 构造适配器。
     *
     * @param delegate 传输实现（{@code Server} 或 {@code Runnable}）
     * @param setting  scatter 配置，端口回退用
     */
    public ScatterNodeServerAdapter(AutoCloseable delegate, ScatterSetting setting) {
        this.delegate = delegate;
        this.setting = setting;
    }

    @Override
    public void start() throws Exception {
        if (delegate instanceof com.chua.common.support.network.server.Server server) {
            server.start();
        } else if (delegate instanceof Runnable runnable) {
            runnable.run();
        }
    }

    @Override
    public void stop() throws Exception {
        if (delegate instanceof com.chua.common.support.network.server.Server server) {
            server.stop();
        } else if (delegate != null) {
            delegate.close();
        }
    }

    @Override
    public int getPort() {
        if (delegate instanceof com.chua.common.support.network.server.Server server) {
            return server.getPort();
        }
        return setting.getPort();
    }
}
