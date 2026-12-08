package com.chua.common.support.network.server.transfer;

/**
 * 连接器能力描述。
 *
 * @author CH
 * @since 4.0.0.51
 * @param name            连接器名称（对应 SPI 扩展名）
 * @param inputType       输入协议类型
 * @param outputType      输出协议类型
 * @param duplex          是否支持全双工
 * @param backpressure    是否支持背压
 */
public record TransferCapability(String name, String inputType, String outputType,
                                boolean duplex, boolean backpressure) {

    /**
     * 三参数构造：默认非全双工、无背压。
     *
     * @param name       连接器名称
     * @param inputType  输入协议类型
     * @param outputType 输出协议类型
     */
    public TransferCapability(String name, String inputType, String outputType) {
        this(name, inputType, outputType, false, false);
    }
}
