package com.chua.deeplearning.support.safetensors;

import com.chua.deeplearning.support.model.DetectionInfo;
import com.chua.deeplearning.support.model.PredictRectangle;
import com.chua.deeplearning.support.translator.ITranslator;
import lombok.extern.slf4j.Slf4j;

import java.util.*;

/**
 * safetensor 通用翻译器，按 模型类型 派发到对应的输入构建/输出解析逻辑。
 * <p>
 * 支持的 模型类型：文档_ocr / 文本_嵌入 / face_detection / detection / 镜像_认可 /
 * llm / vlm / asr / tts / ocr / 镜像_gen / 镜像_增强 / matting / face_掉期 / tryon / music_gen。
 * 推理走 {@link SafeTensorServiceClient} HTTP 调用远端推理服务。
 * </p>
 *
 * @author CH
 * @since 4.0.0
 */
@Slf4j
public class SafeTensorModelTranslator implements ITranslator<Object, Object> {

    /**
     * HTTP 客户端
     */
    private final SafeTensorServiceClient client;

    /**
     * 模型名称
     */
    private final String modelName;

    /**
     * 模型类型（如 face_detection / 文本_嵌入 / ocr）
     */
    private final String modelType;

    /**
     * 构造 SafeTensorModelTranslator 实例。
     *
     * @param host      safetensor服务 主机
     * @param port      safetensor服务 端口
     * @param modelName 模型名称
     * @param modelType 模型类型
     */
    public SafeTensorModelTranslator(String host, int port, String modelName, String modelType) {
        this.client = new SafeTensorServiceClient(host, port);
        this.modelName = modelName;
        this.modelType = modelType;
    }

    /**
     * 名称
    */
    @Override
    public String name() {
        return modelName;
    }

    /**
     * 构造请求并调用 safetensor服务，按 模型类型 解析响应。
     *
     * @param input 输入（字符串 / byte[] / Long / 映射 / 其他）
     * @return 解析后的对象；失败返回 空
     */
    @Override
    public Object translate(Object input) {
        try {
            Map<String, Object> inputMap = buildInput(input);
            Map<String, Object> params = buildParams();
            Map<String, Object> result = client.infer(modelName, modelType, inputMap, params);
            return extractOutput(result);
        } catch (Exception e) {
            log.error("[SafeTensor] 推理失败 [{}:{}]: {}", modelName, modelType, e.getMessage(), e);
            return null;
        }
    }

    /**
     * 构建输入
     *
     * @param input 输入
     * @return 构建输入的结果
     */
    private Map<String, Object> buildInput(Object input) {
        if (input instanceof String text) {
            return Map.of("text", text);
        }
        if (input instanceof byte[] bytes) {
            String base64 = Base64.getEncoder().encodeToString(bytes);
            if ("asr".equals(modelType)) {
                return Map.of("audio", base64);
            }
            return Map.of("image", base64);
        }
        if (input instanceof Long id) {
            return Map.of("class_id", id);
        }
        if (input instanceof Integer id) {
            return Map.of("class_id", id.longValue());
        }
        if (input instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> stringMap = (Map<String, Object>) map;
            return stringMap;
        }
        if (input != null) {
            return Map.of("input", input.toString());
        }
        return Map.of();
    }

    /**
     * 构建参数
     *
     * @return 构建参数的结果
     */
    private Map<String, Object> buildParams() {
        if ("document_ocr".equals(modelType)) {
            // 端到端文档解析输出整页 Markdown，2048 tokens 对长文档偏紧、容易被截断，
            // 这里放宽到 8192；DeepSeek-OCR-2 侧的默认提示词已带 <|grounding|>，无需在此追加。
            return Map.of("max_new_tokens", 8192);
        }
        if ("qwen_svg".equals(modelType)) {
            // SVG 源码（含动画/音频系数）远超普通回复；128 会直接截成半张图。
            return Map.of("max_new_tokens", 8192);
        }
        return Map.of();
    }

    /**
     * extract输出
     *
     * @param result 结果
     * @return extract输出的结果
     */
    private Object extractOutput(Map<String, Object> result) {
        if (result == null) {
            return null;
        }

        return switch (modelType) {
            case "document_ocr" -> result.get("output");
            case "text_embedding" -> parseEmbedding(result);
            case "face_detection" -> parseFaceDetection(result);
            case "detection", "image_recognition" -> parseDetection(result);
            case "llm", "asr", "tts", "ocr" -> {
                Object text = result.get("output");
                if (text == null) {
                    text = result.get("text");
                }
                yield text != null ? text.toString() : "";
            }
            case "vlm" -> {
                // Mirage 等结构化视觉模型返回 dict（scene/objects/text/...），
                // 不能走 toString() 压成文本；其余 VLM 仍取文本输出。
                Object output = result.get("output");
                if (output instanceof Map<?, ?> || output instanceof List<?>) {
                    yield output;
                }
                Object text = output;
                if (text == null) {
                    text = result.get("text");
                }
                yield text != null ? text.toString() : "";
            }
            case "qwen_svg" -> {
                Object text = result.get("output");
                if (text == null) {
                    text = result.get("text");
                }
                // 模型输出是可执行 SVG，先服务端净化再去渲染（前端仍应 iframe sandbox）
                yield text != null ? SvgSanitizer.sanitize(text.toString()) : "";
            }
            case "image_gen", "image_enhance", "matting", "face_swap", "tryon" -> parseImageOutput(result);
            case "music_gen" -> parseAudioOutput(result);
            default -> result;
        };
    }

    /**
     * 解析嵌入
     *
     * @param result 结果
     * @return 解析嵌入的结果
     */
    private Object parseEmbedding(Map<String, Object> result) {
        Object emb = result.get("embedding");
        if (emb instanceof List<?> list) {
            var arr = new float[list.size()];
            for (int i = 0; i < list.size(); i++) {
                arr[i] = ((Number) list.get(i)).floatValue();
            }
            return arr;
        }
        if (emb instanceof float[] arr) {
            return arr;
        }
        if (emb instanceof double[] arr) {
            var f = new float[arr.length];
            for (int i = 0; i < arr.length; i++) {
                f[i] = (float) arr[i];
            }
            return f;
        }
        if (emb instanceof Number n) {
            return new float[]{n.floatValue()};
        }
        return null;
    }

    /**
     * 解析facedetection
     *
     * @param result 结果
     * @return 解析facedetection的结果
     */
    private Object parseFaceDetection(Map<String, Object> result) {
        Object faces = result.get("faces");
        if (faces instanceof List<?> list) {
            return list.stream()
                    .filter(item -> item instanceof Map)
                    .map(item -> toPredictRectangle((Map<String, Object>) item))
                    .toList();
        }
        return List.of();
    }

    /**
     * 解析Detection
     *
     * @param result 结果
     * @return 解析detection的结果
     */
    private Object parseDetection(Map<String, Object> result) {
        Object items = result.get("items");
        if (items instanceof List<?> list) {
            return list.stream()
                    .filter(item -> item instanceof Map)
                    .map(item -> toDetectionInfo((Map<String, Object>) item))
                    .toList();
        }
        Object detections = result.get("detections");
        if (detections instanceof List<?> list) {
            return list.stream()
                    .filter(item -> item instanceof Map)
                    .map(item -> toDetectionInfo((Map<String, Object>) item))
                    .toList();
        }
        return List.of();
    }

    /**
     * 解析镜像输出
     *
     * @param result 结果
     * @return 解析镜像输出的结果
     */
    private Object parseImageOutput(Map<String, Object> result) {
        Object image = result.get("image");
        if (image instanceof String base64) {
            return Base64.getDecoder().decode(base64);
        }
        if (image instanceof byte[] bytes) {
            return bytes;
        }
        return null;
    }

    /**
     * 解析音频输出
     *
     * @param result 结果
     * @return 解析音频输出的结果
     */
    private Object parseAudioOutput(Map<String, Object> result) {
        Object audio = result.get("audio");
        if (audio instanceof String base64) {
            return Base64.getDecoder().decode(base64);
        }
        if (audio instanceof byte[] bytes) {
            return bytes;
        }
        return null;
    }

    /**
     * 转为predictrectangle
     *
     * @param faceMap face映射
     * @return 转为predictrectangle的结果
     */
    private PredictRectangle toPredictRectangle(Map<String, Object> faceMap) {
        float confidence = ((Number) faceMap.getOrDefault("confidence", 0f)).floatValue();
        float x = ((Number) faceMap.getOrDefault("x", 0f)).floatValue();
        float y = ((Number) faceMap.getOrDefault("y", 0f)).floatValue();
        float width = ((Number) faceMap.getOrDefault("width", 0f)).floatValue();
        float height = ((Number) faceMap.getOrDefault("height", 0f)).floatValue();
        int label = ((Number) faceMap.getOrDefault("label", 0)).intValue();
        String labelName = (String) faceMap.getOrDefault("labelName", "face");
        return new PredictRectangle(x, y, width, height, confidence, label, labelName);
    }

    /**
     * 转为detection信息
     *
     * @param itemMap item映射
     * @return 转为detection信息的结果
     */
    private DetectionInfo toDetectionInfo(Map<String, Object> itemMap) {
        String label = (String) itemMap.getOrDefault("label", "unknown");
        float confidence = ((Number) itemMap.getOrDefault("confidence", 0f)).floatValue();
        float x = ((Number) itemMap.getOrDefault("x", 0f)).floatValue();
        float y = ((Number) itemMap.getOrDefault("y", 0f)).floatValue();
        float width = ((Number) itemMap.getOrDefault("width", 0f)).floatValue();
        float height = ((Number) itemMap.getOrDefault("height", 0f)).floatValue();
        return new DetectionInfo(label, confidence, x, y, width, height);
    }
}
