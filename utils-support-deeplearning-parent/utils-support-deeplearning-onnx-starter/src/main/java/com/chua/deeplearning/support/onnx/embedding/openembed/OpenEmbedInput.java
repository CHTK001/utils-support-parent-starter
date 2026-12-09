package com.chua.deeplearning.support.onnx.embedding.openembed;

/**
 * OpenEmbed 嵌入输入：文本（可选 instruction 前缀）或图像字节。
 *
 * <p>当前导出的 ONNX 图只包含文本分支（无视觉塔），因此 {@code imageData} 非空时
 * translator 会明确拒绝而不是返回伪造向量。图像分支待视觉塔单独导出后再启用。</p>
 *
 * @param text        文本；为 {@code null} 时必须有 {@code imageData}
 * @param imageData   图像原始字节（PNG/JPEG）；当前实现不支持
 * @param instruction 可选任务指令，OpenEmbed 官方按「instruction + 空格 + 文本」拼接
 * @author CH
 * @since 4.0.0.43
 */
public record OpenEmbedInput(String text, byte[] imageData, String instruction) {

    /**
     * 纯文本输入。
     *
     * @param text 文本
     * @return 输入
     */
    public static OpenEmbedInput ofText(String text) {
        return new OpenEmbedInput(text, null, null);
    }

    /**
     * 带任务指令的文本输入。
     *
     * @param text        文本
     * @param instruction 任务指令
     * @return 输入
     */
    public static OpenEmbedInput ofText(String text, String instruction) {
        return new OpenEmbedInput(text, null, instruction);
    }

    /**
     * 图像输入（当前不受支持，仅用于表达调用意图）。
     *
     * @param imageData 图像字节
     * @return 输入
     */
    public static OpenEmbedInput ofImage(byte[] imageData) {
        return new OpenEmbedInput(null, imageData, null);
    }
}
