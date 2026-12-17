package com.chua.deeplearning.support.onnx;

import com.chua.deeplearning.support.image.ImageClassifier;
import com.chua.deeplearning.support.model.DetectionInfo;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
/**
 * @作者 CH
*
* @author CH
* @since 4.0.0.42
*/

@Slf4j
public class OnnxImageClassifier implements ImageClassifier {

    /**
     * 模型名称
    */
    private String modelName;
    /**
     * Top-K 采样数量
    */
    private int topK = 5;
    /**
     * 模型路径
    */
    private String modelPath;
    /**
     * 设备类型
    */
    private String device = "cpu";

    /**
     * 创建 onnx镜像classifier 实例
     * @param apiKey API密钥
     */
    public OnnxImageClassifier(String apiKey) {
    }

    /**
     * 模型
    */
    @Override
    public ImageClassifier model(String model) {
        this.modelName = model;
        return this;
    }

    /**
     * 解析模型
     *
     * @return resolve模型的结果
     */
    private String resolveModel() {
        if (modelName == null) {
            throw new IllegalStateException("未指定模型，请通过 .model(\"模型ID\") 指定，可用模型: "
                    + ImageClassifier.listModels());
        }
        return modelName;
    }

    /**
     * topk
    */
    @Override
    public ImageClassifier topK(int topK) {
        this.topK = topK;
        return this;
    }

    /**
     * 模型路径
    */
    @Override
    public ImageClassifier modelPath(String modelPath) {
        this.modelPath = modelPath;
        return this;
    }

    /**
     * Device
    */
    @Override
    public ImageClassifier device(String device) {
        this.device = device;
        return this;
    }

    /**
     * Classify
    */
    @Override
    public String classify(byte[] imageData) {
        return ImageClassifier.create(resolveModel()).topK(topK).modelPath(modelPath).device(device)
                .classify(imageData);
    }

    /**
     * classifytopk
    */
    @Override
    public List<DetectionInfo> classifyTopK(byte[] imageData, int k) {
        return ImageClassifier.create(resolveModel()).topK(topK).modelPath(modelPath).device(device)
                .classifyTopK(imageData,
                                      k);
    }

    /**
     * 多标签属性：转给同一门户的默认实现（翻译器输出 {@code Map<String,Object>}）。
     *
     * <p>不覆写就会落到接口的默认实现（抛「不支持多标签」）——SPI 门面只转发自己认识的方法，
     * 能力扩展后必须先在这里转发一次，否则「门户能力」在 SPI 实例上等于不存在。</p>
     *
     * @param imageData 图像数据
     * @return 属性名 → 值
     */
    @Override
    public Map<String, Object> classifyAttributes(byte[] imageData) {
        return ImageClassifier.create(resolveModel()).topK(topK).modelPath(modelPath).device(device)
                .classifyAttributes(imageData);
    }

}


