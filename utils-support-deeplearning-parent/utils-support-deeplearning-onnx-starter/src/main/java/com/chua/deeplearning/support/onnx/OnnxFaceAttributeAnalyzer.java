package com.chua.deeplearning.support.onnx;

import com.chua.deeplearning.support.face.FaceAttributeAnalyzer;
import com.chua.deeplearning.support.model.FaceAttributeInfo;
import lombok.extern.slf4j.Slf4j;

/**
 * ONNX 人脸属性分析引擎（SPI 提供者="onnx"）。
 *
 * <p>注册表中没有默认的多标签属性模型，必须通过 {@code .model("模型ID")} 显式指定，
 * 否则抛出异常并列出可用模型——不静默回落到单标签分类器（那会把 8 个头砍成 1 个）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class OnnxFaceAttributeAnalyzer implements FaceAttributeAnalyzer {

    /** 模型名称。 */
    private String modelName;

    /** 运行设备。 */
    private String device = "cpu";

    /**
     * 创建实例。
     *
     * @param apiKey API 密钥（本地引擎可空）
     */
    public OnnxFaceAttributeAnalyzer(String apiKey) {
    }

    /**
     * 模型。
     */
    @Override
    public FaceAttributeAnalyzer model(String model) {
        this.modelName = model;
        return this;
    }

    /**
     * 解析模型。
     *
     * @return 模型标识
     */
    private String resolveModel() {
        if (modelName == null || modelName.isBlank()) {
            throw new IllegalStateException("未指定多标签人脸属性模型，请通过 .model(\"模型ID\") 显式指定，"
                    + "可用模型: " + FaceAttributeAnalyzer.listModels());
        }
        return modelName;
    }

    /**
     * 设备。
     */
    @Override
    public FaceAttributeAnalyzer device(String device) {
        this.device = device;
        return this;
    }

    /**
     * 分析。
     */
    @Override
    public FaceAttributeInfo analyze(byte[] imageData) {
        return FaceAttributeAnalyzer.create(resolveModel()).device(device).analyze(imageData);
    }
}
