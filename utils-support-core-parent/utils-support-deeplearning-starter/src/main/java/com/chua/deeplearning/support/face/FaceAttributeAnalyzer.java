package com.chua.deeplearning.support.face;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.config.ModelSetting;
import com.chua.deeplearning.support.engine.AbstractIdentificationEngine;
import com.chua.deeplearning.support.engine.IdentificationEngine;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.model.FaceAttributeInfo;
import com.chua.deeplearning.support.translator.ITranslator;

import java.util.List;

/**
 * 人脸属性分析器：一次推理输出多标签（性别 / 年龄 / 表情 / 口罩 / 眼镜 / 帽子 / 胡子 / 肤色）。
 *
 * <p><b>为什么不复用 {@link com.chua.deeplearning.support.image.ImageClassifier}：</b>
 * 后者的契约是"图像 → 单个类别名"（{@code classify(byte[]) -> String}），一次只能表达一个标签。
 * 多标签模型（如 cface attr 的 8 个头）套进去只能退化成"挑一个看着最重要的"，其余七个头
 * 算完就丢，等于把模型能力砍掉。因此这里独立成能力接口，输出结构化结果
 * {@link FaceAttributeInfo}，与 {@link FaceQualityAssessor} / {@link FaceClarityDetector}
 * 等"一能力一接口"的口径一致。</p>
 *
 * <p>能力的模型目录按能力接口从 {@link ModelRegistry} 枚举；未注册任何多标签模型时
 * {@link #listModels()} 为空，调用方应回落到单标签 {@code ImageClassifier} 或明确报"未启用"。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface FaceAttributeAnalyzer {

    /**
     * 通过 SPI 创建实例（提供者="onnx" 等）。
     *
     * @param provider 提供者名称
     * @param apiKey   API 密钥（本地引擎可空）
     * @return 实例
     */
    static FaceAttributeAnalyzer create(String provider, String apiKey) {
        return ServiceProvider.of(FaceAttributeAnalyzer.class)
                .getNewExtension(provider, apiKey);
    }

    /**
     * 设置提供者。
     *
     * @param provider 提供者名称
     * @return this
     */
    default FaceAttributeAnalyzer provider(String provider) {
        return this;
    }

    /**
     * 设置模型名称。
     *
     * @param model 模型名称
     * @return this
     */
    default FaceAttributeAnalyzer model(String model) {
        return this;
    }

    /**
     * 创建分析器（指定模型）。
     *
     * @param name 模型标识
     * @return 分析器
     */
    static FaceAttributeAnalyzer create(String name) {
        return new DefaultFaceAttributeAnalyzer(AbstractIdentificationEngine.getInstance(), name,
                ModelSetting.builder().build());
    }

    /**
     * 创建分析器（指定模型与配置）。
     *
     * @param name    模型标识
     * @param setting 模型配置
     * @return 分析器
     */
    static FaceAttributeAnalyzer create(String name, ModelSetting setting) {
        return new DefaultFaceAttributeAnalyzer(AbstractIdentificationEngine.getInstance(), name, setting);
    }

    /**
     * 查询该能力下全部可用模型。
     *
     * <p>首次调用时先触发一次注册表发现：否则在"谁都没先碰过引擎"的进程里会返回空目录，
     * 调用方据此以为"没有多标签属性模型"，而模型其实只是还没登记。</p>
     *
     * @return 模型标识列表
     */
    static List<String> listModels() {
        List<String> models = ModelRegistry.getModelIdsByCapability(FaceAttributeAnalyzer.class);
        if (models == null || models.isEmpty()) {
            ModelRegistry.discoverAll();
            models = ModelRegistry.getModelIdsByCapability(FaceAttributeAnalyzer.class);
        }
        return models;
    }

    /**
     * 设置模型路径。
     *
     * @param path 路径
     * @return this
     */
    default FaceAttributeAnalyzer modelPath(String path) {
        return this;
    }

    /**
     * 设置运行设备。
     *
     * @param device 设备
     * @return this
     */
    default FaceAttributeAnalyzer device(String device) {
        return this;
    }

    /**
     * 分析人脸属性。
     *
     * @param imageData 人脸图像字节（建议已按检测框裁剪）
     * @return 属性结果
     */
    FaceAttributeInfo analyze(byte[] imageData);

    /**
     * 该能力当前是否有可用模型（不加载模型，只查注册表）。
     *
     * @return true 表示可分析
     */
    default boolean available() {
        return !listModels().isEmpty();
    }
}

/**
 * 默认人脸属性分析器实现。
 *
 * @author CH
 * @since 4.0.0.51
 */
class DefaultFaceAttributeAnalyzer implements FaceAttributeAnalyzer {

    /** 识别引擎。 */
    private final IdentificationEngine engine;

    /** 模型名称。 */
    private final String modelName;

    /** 模型配置。 */
    @SuppressWarnings("unused")
    private final ModelSetting setting;

    /** 模型路径。 */
    private String modelPath;

    /** 运行设备。 */
    private String device = "cpu";

    /**
     * 构造默认分析器。
     *
     * @param engine    识别引擎
     * @param modelName 模型名称
     * @param setting   模型配置
     */
    DefaultFaceAttributeAnalyzer(IdentificationEngine engine, String modelName, ModelSetting setting) {
        this.engine = engine;
        this.modelName = modelName;
        this.setting = setting;
        if (setting.getModelPath() != null) {
            this.modelPath = setting.getModelPath();
        }
        if (setting.getDevice() != null) {
            this.device = setting.getDevice();
        }
    }

    /**
     * 模型路径。
     */
    @Override
    public FaceAttributeAnalyzer modelPath(String path) {
        this.modelPath = path;
        return this;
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
     * 分析属性。
     *
     * @param imageData 图像数据
     * @return 属性结果
     */
    @Override
    @SuppressWarnings("unchecked")
    public FaceAttributeInfo analyze(byte[] imageData) {
        ITranslator<byte[], FaceAttributeInfo> translator =
                (ITranslator<byte[], FaceAttributeInfo>) engine.get(modelName, ITranslator.class);
        if (translator == null) {
            throw new IllegalStateException("模型未注册: " + modelName
                    + "，可用多标签属性模型: " + FaceAttributeAnalyzer.listModels());
        }
        return translator.translate(imageData);
    }
}
