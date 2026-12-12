package com.chua.support.support.server;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.impl.JdkTcpServer;
import com.chua.common.support.network.tcp.TcpServer;
import com.chua.support.support.spi.SupportAuthenticator;
import com.chua.support.support.spi.SupportPayloadStore;

import java.util.Objects;

/**
 * 服务端装配门户：用现成 JdkTcpServer 承载分片分发帧处理，传输加密沿用 ServerSetting。
 *
 * <p>调用方给端口与（可选）keylog 配置即可：{@code encrypt=true, encryptType=keylog,
 * encryptKey=server:<长期私钥hex>} 时每条连接走流式 keylog 握手、每帧独立临时密钥，
 * 与客户端 {@code JdkTcpClient.encrypt("keylog", "client:<公钥hex>#<指纹>")} 对齐。</p>
 */
public final class SupportTcpServerFactory {

    private SupportTcpServerFactory() {
    }

    /**
     * 按给定设置创建并启动服务端（端口 0 时由系统分配，启动后用 {@link TcpServer#getPort()} 取实际端口）。
     *
     * @param setting             服务端设置（port/host/encrypt*）
     * @param store               载荷数据源
     * @param authenticator       身份认证
     * @param manifestSignSecret  清单签发密钥，非空时发清单前补签
     * @return 已启动的服务端
     */
    public static JdkTcpServer createAndStart(ServerSetting setting, SupportPayloadStore store,
                                              SupportAuthenticator authenticator, String manifestSignSecret) {
        Objects.requireNonNull(setting, "setting");
        JdkTcpServer server = new JdkTcpServer(setting);
        server.setHandler(new SupportTcpServerHandler(store, authenticator, manifestSignSecret));
        server.start();
        return server;
    }

    /**
     * 按给定设置创建并启动服务端（清单不签名）。
     *
     * @param setting       服务端设置
     * @param store         载荷数据源
     * @param authenticator 身份认证
     * @return 已启动的服务端
     */
    public static JdkTcpServer createAndStart(ServerSetting setting, SupportPayloadStore store,
                                              SupportAuthenticator authenticator) {
        return createAndStart(setting, store, authenticator, "");
    }
}
