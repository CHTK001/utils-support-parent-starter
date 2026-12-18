package com.chua.datalake.support.stage.ai;

import com.chua.common.support.spi.annotations.Spi;

/**
 * AI 解析段：把原始内容解析成结构化字段。
 *
 * <pre>{@code
 * {"name": "ai", "instruction": "把 payload 里的订单文本解析成 orderId/amount/status 三个字段"}
 * }</pre>
 *
 * <p>模型必须返回 JSON 对象；返回字段按 {@code merge}（缺省 true）并入信封，
 * 解析失败丢弃该条并留痕。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("parser-ai")
public class AiParser extends AbstractAiJsonStageProcessor {

    @Override
    public String stage() {
        return "parser";
    }

    @Override
    protected String defaultInstruction() {
        return "把输入数据里的原始文本解析成结构化 JSON 对象，字段名保持业务原名，输出 JSON 对象本身。";
    }
}
