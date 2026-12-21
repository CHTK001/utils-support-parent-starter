package com.chua.deeplearning.support.onnx;

import com.chua.deeplearning.support.engine.AbstractIdentificationEngine;
import com.chua.deeplearning.support.image.ImageDetector;
import com.chua.deeplearning.support.model.DetectionInfo;
import com.chua.deeplearning.support.plate.LicensePlateRecognizer;
import com.chua.deeplearning.support.plate.PlateResult;
import com.chua.deeplearning.support.translator.ITranslator;
import com.chua.deeplearning.support.onnx.yolo.plate.translator.Yolo5PlateRecTranslator;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
/**
 * @作者 CH
*
* @author CH
* @since 4.0.0.42
*/

@Slf4j
public class OnnxLicensePlateRecognizer implements LicensePlateRecognizer {

    /**
     * 模型名称
    */
    private String modelName;
    /**
     * 阈值
    */
    private float threshold = 0.5f;
    /**
     * 模型路径
    */
    private String modelPath;
    /**
     * 设备类型
    */
    private String device = "cpu";

    /**
     * 创建 onnx执照铭牌recognizer 实例
     * @param apiKey API密钥
     */
    public OnnxLicensePlateRecognizer(String apiKey) {
    }

    /**
     * 模型
    */
    @Override
    public LicensePlateRecognizer model(String model) {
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
            throw new IllegalStateException("未指定车牌模型，请通过 .model(\"模型ID\") 指定，可用模型: "
                    + LicensePlateRecognizer.listModels());
        }
        return modelName;
    }

    /**
     * 铭牌detect模型
     *
     * @return 铭牌detect模型的结果
     */
    private String plateDetectModel() {
        String m = resolveModel();
        if (m.contains("-detect")) {
            return m;
        }
        if (m.contains("-recognize")) {
            return m.replace("-recognize", "-detect");
        }
        return m + "-detect";
    }

    /**
     * 铭牌rec模型
     *
     * @return 铭牌rec模型的结果
     */
    private String plateRecModel() {
        String m = resolveModel();
        if (m.contains("-recognize")) {
            return m;
        }
        if (m.contains("-detect")) {
            return m.replace("-detect", "-recognize");
        }
        return "crnn-plate-rec";
    }

    /**
     * 阈值
    */
    @Override
    public LicensePlateRecognizer threshold(float threshold) {
        this.threshold = threshold;
        return this;
    }

    /**
     * 模型路径
    */
    @Override
    public LicensePlateRecognizer modelPath(String modelPath) {
        this.modelPath = modelPath;
        return this;
    }

    /**
     * Device
    */
    @Override
    public LicensePlateRecognizer device(String device) {
        this.device = device;
        return this;
    }

    /**
     * Recognize
    */
    @Override
    public String recognize(byte[] imageData) {
        PlateResult pr = recognizePlate(imageData);
        return pr == null ? "" : pr.plateNo();
    }

    /**
     * recognizedetail
     *
     * @param imageData 镜像数据
     * @return recognizeDetail的结果
     */
    @Override
    @SuppressWarnings("unchecked")
    public List<DetectionInfo> recognizeDetail(byte[] imageData) {
        return ImageDetector.create(plateDetectModel())
                .threshold(threshold).modelPath(modelPath).device(device).detect(imageData);
    }

    /**
     * recognize铭牌
     *
     * @param imageData 镜像数据
     * @return recognize铭牌的结果
     */
    @Override
    @SuppressWarnings("unchecked")
    public PlateResult recognizePlate(byte[] imageData) {
        ITranslator<byte[], PlateResult> t =
                (ITranslator<byte[], PlateResult>) AbstractIdentificationEngine.getInstance()
                        .get(plateRecModel(), ITranslator.class);
        if (t == null) {
            throw new IllegalStateException("模型未注册: " + plateRecModel());
        }
        // 显式给的权重路径必须透传到 Translator：识别实现此前只认 jar 内资源，
        // 外部模型（open-anpr 等）会被当成「找不到 *.onnx」。
        if (modelPath != null && !modelPath.isBlank() && t instanceof Yolo5PlateRecTranslator rec) {
            rec.configuredPath(modelPath);
        }
        return t.translate(imageData);
    }

}


