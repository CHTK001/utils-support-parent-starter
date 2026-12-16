package com.chua.deeplearning.support.onnx.face;

import ai.djl.modality.cv.Image;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.translate.Batchifier;
import ai.djl.translate.Translator;
import ai.djl.translate.TranslatorContext;
import com.chua.deeplearning.support.model.FaceAttributeInfo;

/**
 * cface 人脸属性 Translator（单次推理输出 8 个头）。
 *
 * <p><b>模型 I/O（实测自 cface v1.001 的 {@code models/attr.onnx}）：</b></p>
 * <ul>
 *   <li>输入：{@code input} {@code [1,3,112,112]} float32，RGB，<b>直接喂 0~255 原始像素</b>
 *       ——归一化（/255）已经在 ONNX 图内，推理端不能再除；
 *       上游原话："ONNX 图内已含 /255，推理端直接喂 0–255，不要再归一化"；</li>
 *   <li>输出 8 个张量，<b>顺序固定</b>：
 *       {@code gender[1]}, {@code age[101]}, {@code expr[7]}, {@code mask[1]},
 *       {@code glasses[1]}, {@code hat[1]}, {@code beard[1]}, {@code skin[7]}。</li>
 * </ul>
 *
 * <p><b>为什么按顺序读而不是按名读：</b>DJL 的 {@link NDList} 只保序不带名字，
 * 且其中五个张量长度都是 1，无法按形状区分（gender / mask / glasses / hat / beard）。
 * 因此这里用"顺序 + 形状签名"双校验：签名不匹配直接抛可读异常，
 * 而不是把口罩的概率当成帽子的静默错位。</p>
 *
 * <p>后处理口径与上游 {@code ui/cfacetest/engine.py} 的 {@code AttributeNet.predict} 一致：
 * 二值头 sigmoid 后 p&gt;0.5 判定，置信度取 max(p,1-p)；多分类头 softmax 取 argmax 与最大值；
 * 年龄对 101 档分布求期望（软标签训练的期望值，不是 argmax 档位）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class CfaceAttributeTranslator implements Translator<Image, FaceAttributeInfo> {

    /** 输入边长。 */
    private static final int INPUT_SIZE = 112;

    /** 年龄档位数（0~100 岁各一档）。 */
    private static final int AGE_BINS = 101;

    /** 表情类别数。 */
    private static final int EMOTION_CLASSES = 7;

    /** 肤色类别数。 */
    private static final int SKIN_CLASSES = 7;

    /** 期望的输出张量个数。 */
    private static final int OUTPUT_COUNT = 8;

    /** 输出形状签名：与 {@code OUTPUT_COUNT} 一一对应，用于检出重排/改形。 */
    private static final int[] OUTPUT_SHAPE = {1, AGE_BINS, EMOTION_CLASSES, 1, 1, 1, 1, SKIN_CLASSES};

    /**
     * 处理输入：RGB + 直接 resize 112 + 原始 0~255（mean=0、scale=1）。
     */
    @Override
    public NDList processInput(TranslatorContext ctx, Image input) {
        return OnnxImageProcessor.toModelInput(
                input, INPUT_SIZE, INPUT_SIZE,
                3, false, 0f, 1.0f,
                ctx.getNDManager());
    }

    /**
     * 处理输出：解析 8 个头为结构化属性。
     */
    @Override
    public FaceAttributeInfo processOutput(TranslatorContext ctx, NDList list) {
        if (list == null || list.size() != OUTPUT_COUNT) {
            throw new IllegalStateException("cface 属性模型输出个数不符：期望 " + OUTPUT_COUNT
                    + "，实际 " + (list == null ? 0 : list.size()));
        }
        float[][] heads = new float[OUTPUT_COUNT][];
        for (int i = 0; i < OUTPUT_COUNT; i++) {
            heads[i] = list.get(i).toFloatArray();
            if (heads[i].length != OUTPUT_SHAPE[i]) {
                throw new IllegalStateException("cface 属性模型输出形状不符：第 " + i
                        + " 个张量期望长度 " + OUTPUT_SHAPE[i] + "，实际 " + heads[i].length
                        + "（模型导出口径可能已变更，请按新契约更新本 Translator）");
            }
        }

        float genderP = sigmoid(heads[0][0]);
        int gender = genderP > 0.5f ? 1 : 0;

        float[] ageProb = softmax(heads[1]);
        float age = 0f;
        for (int i = 0; i < ageProb.length; i++) {
            age += ageProb[i] * i;
        }

        float[] emotionProb = softmax(heads[2]);
        int emotion = argMax(emotionProb);

        boolean mask = sigmoid(heads[3][0]) > 0.5f;
        float maskScore = binaryScore(heads[3][0]);

        float glassesRaw = heads[4][0];
        boolean glasses = sigmoid(glassesRaw) > 0.5f;

        boolean hat = sigmoid(heads[5][0]) > 0.5f;
        boolean beard = sigmoid(heads[6][0]) > 0.5f;

        float[] skinProb = softmax(heads[7]);
        int skin = argMax(skinProb);

        return new FaceAttributeInfo(
                gender, FaceAttributeInfo.genderLabelOf(gender), binaryScore(heads[0][0]),
                age,
                emotion, FaceAttributeInfo.emotionLabelOf(emotion), emotionProb[emotion],
                mask, maskScore,
                glasses, binaryScore(glassesRaw),
                hat, binaryScore(heads[5][0]),
                beard, binaryScore(heads[6][0]),
                skin, FaceAttributeInfo.skinLabelOf(skin), skinProb[skin]);
    }

    /**
     * sigmoid。
     *
     * @param logit 原始输出
     * @return 概率 0~1
     */
    private static float sigmoid(float logit) {
        return (float) (1.0d / (1.0d + Math.exp(-logit)));
    }

    /**
     * 二值判定置信度：max(p, 1-p)。
     *
     * @param logit 原始输出
     * @return 置信度
     */
    private static float binaryScore(float logit) {
        float p = sigmoid(logit);
        return Math.max(p, 1.0f - p);
    }

    /**
     * softmax（数值稳定版）。
     *
     * @param logits 原始输出
     * @return 概率分布
     */
    private static float[] softmax(float[] logits) {
        float max = logits[0];
        for (float value : logits) {
            max = Math.max(max, value);
        }
        double[] exp = new double[logits.length];
        double sum = 0.0d;
        for (int i = 0; i < logits.length; i++) {
            exp[i] = Math.exp(logits[i] - max);
            sum += exp[i];
        }
        float[] prob = new float[logits.length];
        for (int i = 0; i < logits.length; i++) {
            prob[i] = (float) (exp[i] / sum);
        }
        return prob;
    }

    /**
     * argmax。
     *
     * @param values 概率分布
     * @return 最大项下标
     */
    private static int argMax(float[] values) {
        int index = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[index]) {
                index = i;
            }
        }
        return index;
    }

    /**
     * 输入已含 batch 维，禁用 batchifier。
     */
    @Override
    public Batchifier getBatchifier() {
        return null;
    }
}
