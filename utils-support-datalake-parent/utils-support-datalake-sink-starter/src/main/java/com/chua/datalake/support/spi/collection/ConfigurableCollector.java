package com.chua.datalake.support.spi.collection;

import java.util.Map;

/**
 * 可配置采集器契约。
 *
 * <p>需要构造参数或运行期配置的采集器（脚本、Modbus、TCP/UDP/HTTP/Engine、MQTT 等）
 * 实现本接口，由服务运行时在创建后、启动前统一调用 {@link #configure(Map)} 注入
 * {@code DlServiceDefinition.CollectorSpec#config}，避免运行时按实现类型 instanceof 分支。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ConfigurableCollector {

    /**
     * 注入配置（对应服务定义里的采集器 config 表）。
     *
     * @param config 配置表，可为 null（实现方应忽略空配置）
     */
    void configure(Map<String, Object> config);
}
