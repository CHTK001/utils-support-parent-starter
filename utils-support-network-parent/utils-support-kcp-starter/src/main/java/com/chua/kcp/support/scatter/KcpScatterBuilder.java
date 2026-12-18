package com.chua.kcp.support.scatter;

import com.chua.common.support.scatter.ScatterBuilder;
import com.chua.common.support.scatter.ScatterSetting;

/**
 * KCP 传输的链式构建器（协议固定 {@code kcp}）。
 *
 * <p>与通用 {@link ScatterBuilder} 的区别只在「只能配置 KCP 自己的参数」：
 * {@link #option(String, Object)} 只接受 {@code kcp.*} 前缀，传 {@code dns.*}
 * 之类的别家参数会直接抛 {@link IllegalArgumentException}，避免用户把配置
 * 写到了错误的提供者上（KCP 当前参数固定，保留前缀为后续调参扩展）。</p>
 *
 * <pre>{@code
 * Scatter scatter = KcpScatterBuilder.kcp()
 *         .nodeId("node-kcp@127.0.0.1:19931")
 *         .groupId("kcp-group")
 *         .host("127.0.0.1")
 *         .port(19931)
 *         .servicePath("/kcp-svc")
 *         .seeds("127.0.0.1:19930")
 *         .build();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class KcpScatterBuilder extends ScatterBuilder<KcpScatterBuilder> {

    private KcpScatterBuilder() {
        super("kcp", new ScatterSetting());
    }

    /**
     * 创建 KCP 协议构建器。
     *
     * @return 构建器
     */
    public static KcpScatterBuilder kcp() {
        return new KcpScatterBuilder();
    }

    @Override
    public KcpScatterBuilder option(String key, Object value) {
        if (key == null || !key.startsWith("kcp.")) {
            throw new IllegalArgumentException("KCP 传输不支持该配置项: " + key
                    + "（只允许 kcp.* 前缀；DNS 参数请用 DnsScatterBuilder）");
        }
        return super.option(key, value);
    }
}
