package com.chua.deeplearning.support.onnx.rerank;

import com.chua.common.support.ai.rerank.RerankClient;
import com.chua.common.support.ai.rerank.RerankClientSetting;
import com.chua.common.support.ai.rerank.RerankResult;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.deeplearning.support.engine.AbstractIdentificationEngine;
import com.chua.deeplearning.support.engine.IdentificationEngine;
import com.chua.deeplearning.support.translator.ITranslator;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * ONNX 本地重排客户端（SPI provider = bge / onnx）。
 *
 * <p>按模型标识从本地引擎取 {@link BgeRerankerTranslator}，逐条对
 * 「查询 + 文档」打分并按分数降序返回。兼容 MS MARCO MiniLM / BGE 等单输出交叉编码模型；
 * 模型由注册表按需下载或由 {@code -Drerank.model.dir} 指定目录。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi({"bge", "onnx"})
public class OnnxRerankClient implements RerankClient {

    /**
     * 客户端配置。
     */
    private final RerankClientSetting setting;

    /**
     * 当前模型标识。
     */
    private String model;

    /**
     * 最大输入长度。
     */
    private int maxLength;

    /**
     * 构造客户端。
     *
     * @param setting 客户端配置
     */
    public OnnxRerankClient(RerankClientSetting setting) {
        this.setting = setting == null ? RerankClientSetting.builder().build() : setting;
        this.model = StringUtils.isBlank(this.setting.getModel())
                ? BgeRerankerTranslator.MODEL_ID : this.setting.getModel().trim();
        this.maxLength = this.setting.getMaxLength() > 0 ? this.setting.getMaxLength() : 512;
    }

    /**
     * 设置引擎名（本地实现忽略）。
     */
    @Override
    public RerankClient provider(String provider) {
        this.setting.setProvider(provider);
        return this;
    }

    /**
     * 设置模型标识。
     */
    @Override
    public RerankClient model(String model) {
        this.model = StringUtils.isBlank(model) ? BgeRerankerTranslator.MODEL_ID : model.trim();
        return this;
    }

    /**
     * 设置最大输入长度（当前由翻译器统一按 512 截断）。
     */
    @Override
    public RerankClient maxLength(int maxLength) {
        this.maxLength = maxLength > 0 ? maxLength : 512;
        return this;
    }

    /**
     * 对候选文档重排。
     */
    @Override
    public List<RerankResult> rerank(String query, List<String> documents) {
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        ITranslator<String[], float[]> translator = resolveTranslator();
        List<RerankResult> results = new ArrayList<>(documents.size());
        for (int i = 0; i < documents.size(); i++) {
            float[] score = translator.translate(new String[]{query, documents.get(i)});
            double value = score != null && score.length > 0 && Float.isFinite(score[0]) ? score[0] : 0d;
            results.add(new RerankResult(i, value, documents.get(i)));
        }
        results.sort(Comparator.comparingDouble(RerankResult::score).reversed()
                .thenComparingInt(RerankResult::index));
        return results;
    }

    /**
     * 从本地引擎取翻译器。
     *
     * @return 重排翻译器
     */
    @SuppressWarnings("unchecked")
    private ITranslator<String[], float[]> resolveTranslator() {
        IdentificationEngine engine = AbstractIdentificationEngine.getInstance();
        ITranslator<?, ?> translator = engine.get(model, ITranslator.class);
        if (!(translator instanceof ITranslator)) {
            throw new IllegalStateException("重排模型未注册: " + model);
        }
        return (ITranslator<String[], float[]>) translator;
    }

    /**
     * 关闭客户端（翻译器由引擎缓存，不在此关闭）。
     */
    @Override
    public void close() {
        // 翻译器生命周期归 IdentificationEngine，客户端关闭不销毁共享会话
    }
}
