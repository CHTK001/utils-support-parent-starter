package com.chua.common.support.ai.chat;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;

/**
 * 默认工具结果图片处理：图片改写成文字占位。
 *
 * <p>用于只接受文本 {@code function_call_output} 的模型/网关（如 aidock 会拒绝
 * {@code input_image} content part）。改写后的文字保留图片位置与数量，模型据此仍能
 * 判断"工具产出过图片"，但不会再触发上游校验失败。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@SpiDefault
@Spi(ToolOutputImageHandler.DEFAULT_NAME)
public class TextToolOutputImageHandler implements ToolOutputImageHandler {

    /**
     * 占位说明：明确告诉模型图片被省略，避免它以为工具没有产出。
     */
    private static final String MARKER = "[图片已省略：当前模型不支持在工具结果中携带图片]";

    /**
     * {@inheritDoc}
     *
     * @return text
     */
    @Override
    public String name() {
        return ToolOutputImageHandler.DEFAULT_NAME;
    }

    /**
     * {@inheritDoc}
     *
     * @return false，本实现不保留内联图片
     */
    @Override
    public boolean supportsInlineImage() {
        return false;
    }

    /**
     * {@inheritDoc}
     *
     * @param context 工具结果上下文
     * @return 图片替换为占位文字的结果
     */
    @Override
    public Result adapt(Context context) {
        StringBuilder text = new StringBuilder(context.text() == null ? "" : context.text());
        for (Image image : context.images()) {
            if (!text.isEmpty()) {
                text.append('\n');
            }
            text.append(MARKER).append(' ').append(describe(image));
        }
        return new Result(text.toString(), java.util.List.of());
    }

    /**
     * 生成可辨识的图片描述，data URI 不落原文避免刷屏。
     *
     * @param image 图片
     * @return 描述文本
     */
    private static String describe(Image image) {
        String url = image == null ? null : image.url();
        String mime = image == null ? null : image.mimeType();
        String type = mime == null || mime.isBlank() ? "image" : mime.trim();
        if (url == null || url.isBlank()) {
            return "(" + type + ")";
        }
        if (url.startsWith("data:")) {
            int comma = url.indexOf(',');
            int length = comma < 0 ? url.length() : url.length() - comma - 1;
            return "(" + type + ", base64 " + length + " chars)";
        }
        return "(" + type + ": " + url + ")";
    }
}
