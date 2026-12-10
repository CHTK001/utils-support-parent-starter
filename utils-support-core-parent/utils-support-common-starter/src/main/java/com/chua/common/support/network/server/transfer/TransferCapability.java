package com.chua.common.support.network.server.transfer;

/**
 * 连接器能力描述。
 *
 * <p>能力位回答的是「这个连接器能否原样搬运该能力」，不是「上游模型是否支持」：
 * {@code toolCall} 表示连接器会转换工具定义（请求侧 {@code tools}/{@code tool_choice}）
 * 与工具调用（响应侧 {@code tool_calls} / {@code function_call} / {@code tool_use}），
 * 而不是把它们当普通文本丢掉。模型是否真的会调用工具仍由上游决定。</p>
 *
 * <p>缺省 {@code toolCall=false}：只有真正实现了工具转换的连接器才显式声明
 * {@code true}，避免未实现的连接器被调用方误判为可承载工具调用。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @param name            连接器名称（对应 SPI 扩展名）
 * @param inputType       输入协议类型
 * @param outputType      输出协议类型
 * @param duplex          是否支持全双工
 * @param backpressure    是否支持背压
 * @param toolCall        是否支持工具定义与工具调用转换
 */
public record TransferCapability(String name, String inputType, String outputType,
                                boolean duplex, boolean backpressure, boolean toolCall) {

    /**
     * 五参数构造：默认不支持工具调用转换。
     *
     * @param name         连接器名称
     * @param inputType    输入协议类型
     * @param outputType   输出协议类型
     * @param duplex       是否支持全双工
     * @param backpressure 是否支持背压
     */
    public TransferCapability(String name, String inputType, String outputType,
                              boolean duplex, boolean backpressure) {
        this(name, inputType, outputType, duplex, backpressure, false);
    }

    /**
     * 三参数构造：默认非全双工、无背压、不支持工具调用转换。
     *
     * @param name       连接器名称
     * @param inputType  输入协议类型
     * @param outputType 输出协议类型
     */
    public TransferCapability(String name, String inputType, String outputType) {
        this(name, inputType, outputType, false, false, false);
    }
}
