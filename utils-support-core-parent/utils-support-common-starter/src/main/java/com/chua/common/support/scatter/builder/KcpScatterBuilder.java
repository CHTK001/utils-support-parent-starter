package com.chua.common.support.scatter.builder;

import com.chua.common.support.scatter.ScatterBuilder;
import com.chua.common.support.scatter.ScatterSetting;

/**
 * KCP 传输的链式构建器（协议固定 {@code kcp}）。
 *
 * <p><b>配置入口统一在 common，KCP 实现留在 utils-support-kcp-starter</b>：本类只设置
 * 协议与 {@code options["kcp.*"]}，不 import 任何 KCP 类型；未引入 kcp 模块时运行时会
 * 回落到 tcp 传输（并按历史行为告警）。</p>
 *
 * <p>{@link #option(String, Object)} 只接受 {@code kcp.*} 前缀：传 {@code dns.*} 之类的
 * 别家参数会直接抛 {@link IllegalArgumentException}，避免配置串提供者。KCP 参数当前固定
 * （MTU 1400、{@code nodelay(1,2,true)}），保留前缀为后续调参扩展。</p>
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
        super.option(key, value);
        return this;
    }
}
