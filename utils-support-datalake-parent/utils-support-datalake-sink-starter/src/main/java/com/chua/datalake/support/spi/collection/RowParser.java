package com.chua.datalake.support.spi.collection;

import java.util.List;
import java.util.Map;

/**
 * 行解析 SPI：协议无关的「字节载荷 → 行列表」语义归一。
 *
 * <p>主动采集器的职责边界自此分明：采集器只管搬运（连接/收发/调度/投递），
 * 本层单管解码。新增厂商协议 = 新增一个实现 +
 * {@code META-INF/extensions/com.chua.datalake.support.spi.collection.RowParser}
 * 索引一行，采集器与管线不改。</p>
 *
 * <p>两个入口对应两类载荷形态，缺省实现互不冒充：</p>
 * <ul>
 *   <li>{@link #parseLines(List, Map)}：按行切分的载荷（TCP 流式逐行），
 *       每行独立成行（JSON 对象展开、其余包 {@code value}）；</li>
 *   <li>{@link #parseWhole(byte[], Map)}：整包载荷（UDP 单报文 / HTTP 响应体），
 *       JSON 数组逐元素成行、JSON 对象一行、像 JSON 的文本按上两条、其余包 {@code value}。</li>
 * </ul>
 *
 * <p>畸形载荷不得静默吞：实现可抛异常由采集器计失败，
 * 或按本协议「像 JSON 才展开、否则原文包 value」降级，二选一写明。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface RowParser {

    /**
     * 解析器名称（配置按此名取用，如 {@code json}、{@code text}）。
     *
     * @return 名称
     */
    String name();

    /**
     * 注入配置（对应采集器 config 表里的 {@code parserScript/parserEngine/parserMode} 等键）。
     *
     * <p>需要脚本路径/引擎等构造参数的解析器（如脚本解析器）实现本方法，
     * 由基类在按名取到实例后、启动前统一调用，避免采集器按实现类型分支。
     * 无需配置的实现可不覆盖。</p>
     *
     * @param config 配置表，可为 null（实现方应忽略空配置）
     */
    default void configure(Map<String, Object> config) {
    }

    /**
     * 按行载荷 → 行列表（TCP 流式）。
     *
     * @param lines   已按行切分的文本行（不含换行符，空行由实现决定跳过）
     * @param context 上下文（源名/时刻等，可为 null）
     * @return 行列表（空列表表示本轮无行）
     */
    List<Map<String, Object>> parseLines(List<String> lines, Map<String, Object> context);

    /**
     * 整包载荷 → 行列表（UDP 报文 / HTTP 响应体）。
     *
     * @param payload 原始字节（整包）
     * @param context 上下文（源名/时刻等，可为 null）
     * @return 行列表（空表示本包无行）
     */
    List<Map<String, Object>> parseWhole(byte[] payload, Map<String, Object> context);
}
