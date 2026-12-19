package com.chua.deeplearning.support.feature;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.deeplearning.support.engine.ModelRegistry;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 特征模型输出契约。维度由翻译器声明，不触发模型下载或推理。
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class FeatureModelMetadata {

    /** 不允许实例化工具类。 */
    private FeatureModelMetadata() {
    }

    /**
     * 查询当前注册模型的固定输出维度；未声明或不属于特征能力时返回 0。
     * 外部目录复用模板翻译器，因此沿用相同的输出契约。
     *
     * @param modelId 模型标识或已注册的外部目录
     * @return 固定输出维度，0 表示未知
     */
    public static int dimensionOf(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return 0;
        }
        ModelRegistry.Entry entry = ModelRegistry.get(modelId);
        if (entry == null) {
            ModelRegistry.discoverAll();
            entry = ModelRegistry.get(modelId);
        }
        if (entry == null || entry.capabilityInterface() != FeatureExtractor.class
                || entry.outputType() != float[].class) {
            return 0;
        }
        Class<?> translator = ReflectUtils.forName(entry.translatorClassName());
        OutputDimension declared = ReflectUtils.findClassAnnotation(translator, OutputDimension.class);
        return declared == null ? 0 : Math.max(0, declared.value());
    }

    /** 翻译器输出的固定向量维度；不得用输入大小或未执行的配置值代替。 */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    public @interface OutputDimension {
        /**
         * 输出向量长度。
         *
         * @return 正整数维度
         */
        int value();
    }
}
