package com.chua.common.support.network.server.transfer;

import java.util.Map;

/**
 * 传输上下文。
 *
 * <p>描述一次传输的源端、目标端与配置。协议转换连接器据此决定目标语义
 * 与载荷的构造方式；配置映射承载连接器的专有参数。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @param source 源端标识
 * @param target 目标端标识
 * @param config 配置映射，不可变拷贝
 */
public record TransferContext(String source, String target, Map<String, Object> config) {

    /**
     * 两参数构造：配置默认为空映射。
     *
     * @param source 源端标识
     * @param target 目标端标识
     */
    public TransferContext(String source, String target) {
        this(source, target, Map.of());
    }

    /**
     * 三参数构造：对配置做防御性不可变拷贝。
     *
     * @param source 源端标识
     * @param target 目标端标识
     * @param config 配置映射；null 视为空映射
     */
    public TransferContext {
        config = config == null ? Map.of() : Map.copyOf(config);
    }
}
