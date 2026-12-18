package com.chua.datalake.support.spi.stage;

import com.chua.datalake.support.model.DataEnvelope;

import java.util.Map;

/**
 * 管线处理段 SPI。
 *
 * <p>一条管线在投递到 {@link com.chua.datalake.support.spi.sink.DataSink} 之前，
 * 按 DSL 声明的顺序依次经过四段处理：</p>
 * <ol>
 *   <li>{@code filter} — 过滤，不满足条件的数据被丢弃，不再进入后续段</li>
 *   <li>{@code parser} — 解析，把原始字符串等内容解析成结构化字段</li>
 *   <li>{@code cleaner} — 清洗，去掉空值、首尾空白等噪声</li>
 *   <li>{@code standardizer} — 标准化，统一字段名与大小写</li>
 * </ol>
 *
 * <p>实现类标注 {@code @Spi("段名-实现名")}（如 {@code filter-null}），并把全限定类名写入
 * {@code META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor}。
 * 管线 DSL 里 filter 段的 {@code {"name": "null"}} 按「段名 + '-' + 实现名」查找，
 * 即 {@code filter-null}；沿用短横线是因为 SPI 名称里的冒号优先被解析为「描述类型」分隔符。</p>
 *
 * <p><b>返回语义</b>：返回 {@code false} 表示该条数据在本段被丢弃，引擎停止后续段与 Sink；
 * 抛出异常表示本段执行失败，同样不再进入后续段。实现方应把丢弃原因写入
 * {@link DataEnvelope#addTrace(String)}，否则运维只能看到「数据没落库」而无法定位。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface StageProcessor {

    /**
     * 所属处理段。
     *
     * @return {@code filter} / {@code parser} / {@code cleaner} / {@code standardizer}
     */
    String stage();

    /**
     * 实现名，与 DSL 的 {@code name} 字段对应。
     *
     * @return 实现名（如 {@code null}、{@code json}、{@code trim}）
     */
    String type();

    /**
     * 实现当前是否可运行。
     *
     * <p>默认恒为 true；需要外部依赖的实现（如 {@code *-ai} 段依赖宿主装配的
     * {@code ChatClient}）覆写本方法，供 {@code GET /v2/datalake/stages} 如实展示。
     * 不可用时 {@link #process} 仍必须 fail-closed（丢弃并留痕），不能静默放行。</p>
     *
     * @return true 表示可运行
     */
    default boolean available() {
        return true;
    }

    /**
     * 处理一条数据信封。
     *
     * <p>允许直接修改 {@code envelope.getParsed()}、{@code topics} 等字段；返回 {@code true}
     * 表示通过本段，{@code false} 表示丢弃。</p>
     *
     * @param envelope 数据信封，不为 null
     * @param config   DSL 中该处理器条目除 {@code name} 外的全部参数
     * @return true 通过；false 丢弃
     */
    boolean process(DataEnvelope envelope, Map<String, Object> config);
}
