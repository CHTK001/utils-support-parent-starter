package com.chua.deeplearning.support.onnx.face;

import ai.djl.modality.cv.Image;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.NDManager;
import ai.djl.translate.Batchifier;
import ai.djl.translate.Translator;
import ai.djl.translate.TranslatorContext;

/**
 * faceplugin 人脸特征提取翻译器（Inception-Rnet-v50）。
 *
 * <p>模型：irn50_pytorch
 * 输入：1x3x128x128 RGB，按 /256 归一化
 * 输出：256 维嵌入（irn50 内部已用 torch.maximum 合并两段 256 维），
 * 输出阶段只需做 L2 归一化。
 *
 * <p>传入本翻译器之前，人脸图像必须先完成对齐（基于人脸关键点）。
 * 对齐参数：lefteyex=48、lefteyey=64、righteyex=40（取自 Python SDK）。
 *
 * @author CH
 * @since 2026-08-08
 */
@com.chua.deeplearning.support.feature.FeatureModelMetadata.OutputDimension(256)
public class FacePluginFeatureTranslator implements Translator<Image, float[]> {

    /**
     * 输入尺寸
    */
    private static final int INPUT_SIZE = 128;
    /**
     * 归一化均值
     */
    private static final float MEAN = 0.0f;
    /**
     * 归一化缩放
     */
    private static final float STD = 256.0f;

    /**
     * 创建 faceplugin特征translator 实例
    */
    public FacePluginFeatureTranslator() {
    }

    /**
     * 处理输入
    */
    @Override
    public NDList processInput(TranslatorContext ctx, Image input) {
        if (input.getHeight() != INPUT_SIZE || input.getWidth() != INPUT_SIZE) {
            input = input.resize(INPUT_SIZE, INPUT_SIZE, false);
        }
        // RGB CHW + /256 归一化
        return OnnxImageProcessor.toModelInput(
                input, INPUT_SIZE, INPUT_SIZE,
                3, false, MEAN, 1.0f / STD,
                ctx.getNDManager());
    }

    /**
     * 处理输出
    */
    @Override
    public float[] processOutput(TranslatorContext ctx, NDList list) {
        NDArray array = list.singletonOrThrow();
        float[] raw = array.toFloatArray();

        // irn50.forward 内部已做 torch.max(前半, 后半)，模型直接输出 256 维
        // 这里只需 L2 归一化
        float norm = 0.0f;
        for (float v : raw) {
            norm += v * v;
        }
        norm = (float) Math.sqrt(norm);
        if (norm > 0.0f) {
            for (int i = 0; i < raw.length; i++) {
                raw[i] /= norm;
            }
        }

        return raw;
    }

    /**
     * 获取Batchifier
    */
@Override
    public Batchifier getBatchifier() {
 // 输入已包含 批量 维（shape [1, C, H, W]），无需 batchifier 再次叠加
        return null;
    }
}
