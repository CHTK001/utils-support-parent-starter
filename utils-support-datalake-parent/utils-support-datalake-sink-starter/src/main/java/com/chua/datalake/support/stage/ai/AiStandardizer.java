package com.chua.datalake.support.stage.ai;

import com.chua.common.support.spi.annotations.Spi;

/**
 * AI 标准化段：由模型统一字段名与取值格式。
 *
 * <pre>{@code
 * {"name": "ai", "instruction": "字段名统一小写并用下划线连接，日期统一 yyyy-MM-dd"}
 * }</pre>
 *
 * <p>模型必须返回 JSON 对象；返回字段按 {@code merge}（缺省 true）并入信封，
 * 解析失败丢弃该条并留痕。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("standardizer-ai")
public class AiStandardizer extends AbstractAiJsonStageProcessor {

    @Override
    public String stage() {
        return "standardizer";
    }

    @Override
    protected String defaultInstruction() {
        return "标准化输入数据：字段名统一小写并用下划线连接，保留结构，输出标准化后的 JSON 对象。";
    }
}
