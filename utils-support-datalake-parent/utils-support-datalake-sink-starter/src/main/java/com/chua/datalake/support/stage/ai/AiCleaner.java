package com.chua.datalake.support.stage.ai;

import com.chua.common.support.spi.annotations.Spi;

/**
 * AI 清洗段：由模型去掉空白、空值与噪声字段。
 *
 * <pre>{@code
 * {"name": "ai", "instruction": "去掉所有空字符串字段，并把多余空白压缩成一个空格"}
 * }</pre>
 *
 * <p>模型必须返回 JSON 对象；返回字段按 {@code merge}（缺省 true）并入信封，
 * 解析失败丢弃该条并留痕。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("cleaner-ai")
public class AiCleaner extends AbstractAiJsonStageProcessor {

    @Override
    public String stage() {
        return "cleaner";
    }

    @Override
    protected String defaultInstruction() {
        return "清洗输入数据：去掉空值字段、压缩多余空白、裁剪首尾空格，输出清洗后的 JSON 对象。";
    }
}
