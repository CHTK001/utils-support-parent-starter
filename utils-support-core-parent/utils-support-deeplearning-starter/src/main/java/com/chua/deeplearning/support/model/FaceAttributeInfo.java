package com.chua.deeplearning.support.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 人脸属性分析结果（多标签一次输出）。
 *
 * <p>与 {@link FaceQualityInfo} 同一口径：只承载模型真实算出的字段，缺失能力用 {@code false}
 * 或 {@code 0} 表达，不做"猜一个值"的兜底。分区含义：
 * <ul>
 *   <li>性别：{@code gender} 0=男性 1=女性（模型口径），{@code genderLabel} 为中文标签；</li>
 *   <li>年龄：{@code age} 为 101 档分布的期望值（年），非整数档位；</li>
 *   <li>表情：{@code emotion} 索引 + {@code emotionLabel} 中文标签；</li>
 *   <li>二值四件套：口罩 / 眼镜 / 帽子 / 胡子，各带 sigmoid 置信度；</li>
 *   <li>肤色：{@code skin} 索引 + 中文标签。</li>
 * </ul>
 * 置信度为该标签的"判定置信度"（二值取 max(p, 1-p)，多分类取 softmax 最大值），
 * 与上游 {@code ui/cfacetest/engine.py} 的输出口径一致。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public record FaceAttributeInfo(
        int gender,
        String genderLabel,
        float genderScore,
        float age,
        int emotion,
        String emotionLabel,
        float emotionScore,
        boolean mask,
        float maskScore,
        boolean glasses,
        float glassesScore,
        boolean hat,
        float hatScore,
        boolean beard,
        float beardScore,
        int skin,
        String skinLabel,
        float skinScore) {

    /** 性别标签（索引与模型 sigmoid 口径一致）。 */
    private static final String[] GENDER_LABELS = {"男性", "女性"};

    /** 表情标签（顺序固定，不得重排：模型 softmax 索引即此处下标）。 */
    private static final String[] EMOTION_LABELS = {"愤怒", "厌恶", "恐惧", "开心", "悲伤", "惊讶", "平静"};

    /** 肤色标签（顺序固定：模型 softmax 索引即此处下标）。 */
    private static final String[] SKIN_LABELS = {"白种", "黑种", "印度", "东亚", "东南亚", "中东", "拉美"};

    /**
     * 性别中文标签。
     *
     * @param index 性别索引（0=男性 1=女性）
     * @return 中文标签；越界返回"未知"
     */
    public static String genderLabelOf(int index) {
        return index >= 0 && index < GENDER_LABELS.length ? GENDER_LABELS[index] : "未知";
    }

    /**
     * 表情中文标签。
     *
     * @param index 表情索引 0~6
     * @return 中文标签；越界返回"未知"
     */
    public static String emotionLabelOf(int index) {
        return index >= 0 && index < EMOTION_LABELS.length ? EMOTION_LABELS[index] : "未知";
    }

    /**
     * 肤色中文标签。
     *
     * @param index 肤色索引 0~6
     * @return 中文标签；越界返回"未知"
     */
    public static String skinLabelOf(int index) {
        return index >= 0 && index < SKIN_LABELS.length ? SKIN_LABELS[index] : "未知";
    }

    /**
     * 转成可直接序列化的有序 Map（前端/日志按这个结构读，避免各处再拼一遍）。
     *
     * @return 属性键值对，顺序固定
     */
    public Map<String, Object> toMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("gender", genderLabel);
        map.put("genderScore", genderScore);
        map.put("age", age);
        map.put("emotion", emotionLabel);
        map.put("emotionScore", emotionScore);
        map.put("mask", mask);
        map.put("maskScore", maskScore);
        map.put("glasses", glasses);
        map.put("glassesScore", glassesScore);
        map.put("hat", hat);
        map.put("hatScore", hatScore);
        map.put("beard", beard);
        map.put("beardScore", beardScore);
        map.put("skin", skinLabel);
        map.put("skinScore", skinScore);
        return map;
    }
}
