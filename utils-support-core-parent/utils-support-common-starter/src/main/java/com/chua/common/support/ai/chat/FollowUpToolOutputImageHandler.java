package com.chua.common.support.ai.chat;

import com.chua.common.support.spi.annotations.Spi;

import java.util.List;

/**
 * 工具结果图片处理：图片移到后续 user 消息。
 *
 * <p>用于「工具结果只收文本、但模型本身支持看图」的情况：工具结果里去掉图片并留一句
 * 提示，调用方把图片作为下一条 user 消息的 {@code input_image} 发送，图片不丢、也不
 * 触发 {@code function_call_output} 上游校验。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("follow-up-user")
public class FollowUpToolOutputImageHandler implements ToolOutputImageHandler {

    /**
     * 实现名。
     */
    private static final String NAME = "follow-up-user";

    /**
     * 图片搬走后的提示，避免模型以为工具没有产出图片。
     */
    private static final String MARKER = "[图片已移到下一条用户消息]";

    /**
     * {@inheritDoc}
     *
     * @return follow-up-user
     */
    @Override
    public String name() {
        return NAME;
    }

    /**
     * {@inheritDoc}
     *
     * @return false，本实现不把图片留在工具结果里
     */
    @Override
    public boolean supportsInlineImage() {
        return false;
    }

    /**
     * {@inheritDoc}
     *
     * @param context 工具结果上下文
     * @return 文字结果与待附加图片
     */
    @Override
    public Result adapt(Context context) {
        List<Image> images = context.images();
        if (images.isEmpty()) {
            return new Result(context.text(), List.of());
        }
        StringBuilder text = new StringBuilder(context.text() == null ? "" : context.text());
        if (!text.isEmpty()) {
            text.append('\n');
        }
        text.append(MARKER);
        return new Result(text.toString(), images);
    }
}
