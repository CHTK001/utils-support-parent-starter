package com.chua.common.support.ai.chat;

import com.chua.common.support.spi.annotations.Spi;

import java.util.List;

/**
 * 工具结果图片处理：保留内联图片。
 *
 * <p>仅用于确认上游支持 {@code function_call_output} 内联 {@code input_image} 的模型；
 * 默认不用它。选择本实现时调用方原样发送结构化 content parts，不做文字化。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("inline")
public class InlineToolOutputImageHandler implements ToolOutputImageHandler {

    /**
     * 实现名。
     */
    private static final String NAME = "inline";

    /**
     * {@inheritDoc}
     *
     * @return inline
     */
    @Override
    public String name() {
        return NAME;
    }

    /**
     * {@inheritDoc}
     *
     * @return true，保留内联图片
     */
    @Override
    public boolean supportsInlineImage() {
        return true;
    }

    /**
     * {@inheritDoc}
     *
     * @param context 工具结果上下文
     * @return 原样文字
     */
    @Override
    public Result adapt(Context context) {
        return new Result(context.text(), List.of());
    }
}
