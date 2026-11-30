package com.chua.deeplearning.support.onnx.moderation;

import com.chua.common.support.ai.moderation.ModerationClient;
import com.chua.common.support.ai.moderation.ModerationClientSetting;
import com.chua.common.support.ai.moderation.ModerationResult;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.deeplearning.support.engine.AbstractIdentificationEngine;
import com.chua.deeplearning.support.engine.IdentificationEngine;
import com.chua.deeplearning.support.translator.ITranslator;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ONNX 本地内容审核客户端（SPI provider = toxic-bert / onnx）。
 *
 * <p>使用 Toxic-BERT 系列模型对文本做多标签审核；阈值默认 0.5。
 * 图片审核未实现，调用时明确抛出 {@link UnsupportedOperationException}。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi({"toxic-bert", "onnx"})
public class OnnxModerationClient implements ModerationClient {

    /**
     * 客户端配置。
     */
    private final ModerationClientSetting setting;

    /**
     * 当前模型标识。
     */
    private String model;

    /**
     * 命中阈值。
     */
    private double threshold;

    /**
     * 构造客户端。
     *
     * @param setting 客户端配置
     */
    public OnnxModerationClient(ModerationClientSetting setting) {
        this.setting = setting == null ? ModerationClientSetting.builder().build() : setting;
        this.model = StringUtils.isBlank(this.setting.getModel())
                ? ToxicBertTranslator.MODEL_ID : this.setting.getModel().trim();
        this.threshold = this.setting.getThreshold() >= 0d && this.setting.getThreshold() <= 1d
                ? this.setting.getThreshold() : 0.5d;
    }

    /**
     * 设置模型标识。
     */
    @Override
    public ModerationClient model(String model) {
        this.model = StringUtils.isBlank(model) ? ToxicBertTranslator.MODEL_ID : model.trim();
        return this;
    }

    /**
     * 设置命中阈值。
     */
    @Override
    public ModerationClient threshold(double threshold) {
        if (!Double.isFinite(threshold) || threshold < 0d || threshold > 1d) {
            throw new IllegalArgumentException("审核阈值必须为 [0, 1] 范围的有限数: " + threshold);
        }
        this.threshold = threshold;
        return this;
    }

    /**
     * 审核文本。
     */
    @Override
    public ModerationResult moderate(String text) {
        ITranslator<String, float[]> translator = resolveTranslator();
        float[] scores = translator.translate(text == null ? "" : text);
        String[] labels = ToxicBertTranslator.labelsFor(model);
        Map<String, Double> categories = new LinkedHashMap<>();
        double max = 0d;
        if (scores != null) {
            for (int i = 0; i < scores.length; i++) {
                String label = i < labels.length && StringUtils.isNotBlank(labels[i])
                        ? labels[i] : "label_" + i;
                double value = Float.isFinite(scores[i]) ? Math.max(0d, Math.min(1d, scores[i])) : 0d;
                categories.put(label, value);
                max = Math.max(max, value);
            }
        }
        return new ModerationResult(max >= threshold, categories, max, model);
    }

    /**
     * 从本地引擎取翻译器。
     *
     * @return 审核翻译器
     */
    @SuppressWarnings("unchecked")
    private ITranslator<String, float[]> resolveTranslator() {
        IdentificationEngine engine = AbstractIdentificationEngine.getInstance();
        ITranslator<?, ?> translator = engine.get(model, ITranslator.class);
        if (!(translator instanceof ITranslator)) {
            throw new IllegalStateException("审核模型未注册: " + model);
        }
        return (ITranslator<String, float[]>) translator;
    }

    /**
     * 关闭客户端（翻译器由引擎缓存，不在此关闭）。
     */
    @Override
    public void close() {
        // 翻译器生命周期归 IdentificationEngine，客户端关闭不销毁共享会话
    }
}
