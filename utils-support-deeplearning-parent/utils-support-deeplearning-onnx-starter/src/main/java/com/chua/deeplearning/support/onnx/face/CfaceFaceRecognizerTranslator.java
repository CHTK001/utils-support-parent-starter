package com.chua.deeplearning.support.onnx.face;

import ai.djl.modality.cv.Image;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.translate.Batchifier;
import ai.djl.translate.Translator;
import ai.djl.translate.TranslatorContext;
import com.chua.deeplearning.support.feature.FeatureModelMetadata;

/**
 * cface 人脸识别 Translator（轻量 128 维嵌入，LFW 10 折 0.9898）。
 *
 * <p><b>模型 I/O（实测自 cface v1.001 的 {@code models/rec.onnx}）：</b></p>
 * <ul>
 *   <li>输入：{@code input} {@code [batch,3,112,112]} float32，RGB，<b>直接 resize 112（不 letterbox）</b>，
 *       再 /255；</li>
 *   <li>输出：{@code output} {@code [batch,128]}，模型内部已做 L2 归一化（实测原始向量范数 = 1.0000）。</li>
 * </ul>
 *
 * <p><b>与现有 512 维特征模型不可混用：</b>{@code FaceClientManager} 的向量索引按维度建库、
 * 换维度即互相破坏。本模型声明 {@link FeatureModelMetadata.OutputDimension} 为 128，
 * 建库维度会自动跟随模型声明（{@code featureDimension()} 优先取声明值），
 * 因此它必须落在<b>独立的索引命名</b>下，不能与 arc-face 等 512 维模型共用同一份索引文件。</p>
 *
 * <p>上游阈值口径（余弦，越大越像）：1:1 核验 0.40、1:N 检索 0.55~0.65、聚类去重 0.70。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@FeatureModelMetadata.OutputDimension(128)
public class CfaceFaceRecognizerTranslator implements Translator<Image, float[]> {

    /** 输入边长（上游直接 resize，不保持纵横比）。 */
    private static final int INPUT_SIZE = 112;

    /**
     * 处理输入：RGB + 直接 resize 112 + /255（mean=0、scale=1/255）。
     */
    @Override
    public NDList processInput(TranslatorContext ctx, Image input) {
        return OnnxImageProcessor.toModelInput(
                input, INPUT_SIZE, INPUT_SIZE,
                3, false, 0f, 1.0f / 255.0f,
                ctx.getNDManager());
    }

    /**
     * 处理输出：128 维嵌入，再补一次 L2 归一化（归一化失败时保持原值，不产出 NaN）。
     */
    @Override
    public float[] processOutput(TranslatorContext ctx, NDList list) {
        NDArray array = list.singletonOrThrow();
        float[] features = array.toFloatArray();
        double norm = 0.0d;
        for (float feature : features) {
            norm += (double) feature * feature;
        }
        norm = Math.sqrt(norm);
        if (norm > 1e-12) {
            for (int i = 0; i < features.length; i++) {
                features[i] = (float) (features[i] / norm);
            }
        }
        return features;
    }

    /**
     * 输入已含 batch 维，禁用 batchifier。
     */
    @Override
    public Batchifier getBatchifier() {
        return null;
    }
}
