package com.chua.deeplearning.support.onnx.moderation;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.chua.deeplearning.support.engine.ModelRegistry;
import com.chua.deeplearning.support.translator.ITranslator;
import com.chua.common.support.utils.NativeLoader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Toxic-BERT 文本审核翻译器（ONNX）。
 *
 * <p>输入单段文本，输出各违规分类的概率（sigmoid）。标签优先读模型目录
 * {@code config.json} 的 {@code id2label}，缺失时回退 Toxic-BERT 的 6 个标准分类。</p>
 *
 * <p>模型目录解析顺序：系统属性 {@code moderation.model.dir} → 注册表外部目录 →
 * 注册表下载缓存；目录内需有 {@code model.onnx} 与 {@code tokenizer.json}。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
public class ToxicBertTranslator implements ITranslator<String, float[]>, AutoCloseable {

    /**
     * 默认模型标识（与注册表一致）。
     */
    public static final String MODEL_ID = "toxic-bert";

    /**
     * 默认最大序列长度。
     */
    private static final int DEFAULT_MAX_LEN = 512;

    /**
     * Toxic-BERT 标准标签（config.json 缺失时使用）。
     */
    private static final String[] DEFAULT_LABELS = {
            "toxic", "severe_toxic", "obscene", "threat", "insult", "identity_hate"
    };

    /**
     * 模型标识 → 标签表缓存（跨翻译器实例共享，避免依赖引擎返回对象的具体类型）。
     */
    private static final Map<String, String[]> LABEL_CACHE = new ConcurrentHashMap<>();

    /**
     * ONNX 运行环境。
     */
    private OrtEnvironment env;

    /**
     * ONNX 会话。
     */
    private OrtSession session;

    /**
     * 分词器。
     */
    private HuggingFaceTokenizer tokenizer;

    /**
     * 输入名集合。
     */
    private Set<String> inputNames;

    /**
     * 标签表。
     */
    private String[] labels = DEFAULT_LABELS;

    /**
     * 模型标识。
     */
    private final String modelId;

    /**
     * 默认构造。
     */
    public ToxicBertTranslator() {
        this(MODEL_ID);
    }

    /**
     * 指定模型标识构造。
     *
     * @param modelId 注册表标识
     */
    public ToxicBertTranslator(String modelId) {
        this.modelId = modelId == null || modelId.isBlank() ? MODEL_ID : modelId.trim();
    }

    /**
     * 翻译器名称。
     */
    @Override
    public String name() {
        return modelId;
    }

    /**
     * 返回标签表。
     *
     * @return 与输出维度对齐的标签
     */
    public String[] labels() {
        return labels.clone();
    }

    /**
     * 按模型标识读取标签表（不要求调用方持有翻译器实例）。
     *
     * <p>引擎可能返回代理对象，调用方不能依赖 {@code instanceof} 取标签；
     * 这里按模型目录的 {@code config.json} 读取并缓存。</p>
     *
     * @param modelId 模型标识
     * @return 标签表
     */
    public static String[] labelsFor(String modelId) {
        String id = modelId == null || modelId.isBlank() ? MODEL_ID : modelId.trim();
        String[] cached = LABEL_CACHE.get(id);
        if (cached != null) {
            return cached.clone();
        }
        String[] resolved = readLabels(resolveModelDir(id).resolve("config.json"));
        LABEL_CACHE.put(id, resolved);
        return resolved.clone();
    }

    /**
     * 加载模型、分词器与标签。
     *
     * @throws Exception 加载失败
     */
    private synchronized void prepare() throws Exception {
        if (session != null) {
            return;
        }
        Path dir = resolveModelDir(modelId);
        Path model = dir.resolve("model.onnx");
        Path tk = dir.resolve("tokenizer.json");
        if (!Files.isRegularFile(model) || !Files.isRegularFile(tk)) {
            throw new IllegalStateException("审核模型目录缺少 model.onnx / tokenizer.json: " + dir);
        }
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setIntraOpNumThreads(Math.min(8, Runtime.getRuntime().availableProcessors()));
        session = env.createSession(model.toString(), options);
        inputNames = session.getInputNames();
        tokenizer = HuggingFaceTokenizer.builder()
                .optTokenizerPath(tk)
                .optPadding(true)
                .optTruncation(true)
                .optMaxLength(DEFAULT_MAX_LEN)
                .build();
        labels = readLabels(dir.resolve("config.json"));
        LABEL_CACHE.put(modelId, labels);
        log.info("[Moderation] ONNX 已加载: {} labels={}", model, labels.length);
    }

    /**
     * 解析模型目录。
     *
     * @return 模型目录
     */
    private static Path resolveModelDir(String modelId) {
        String explicit = System.getProperty("moderation.model.dir");
        if (explicit != null && !explicit.isBlank()) {
            Path path = Path.of(explicit.trim());
            if (Files.isDirectory(path)) {
                return path;
            }
            Path parent = path.getParent();
            if (parent == null) {
                throw new IllegalStateException("审核模型目录无效: " + explicit
                        + "（-Dmoderation.model.dir 需指向包含 model.onnx + tokenizer.json 的目录或文件路径）");
            }
            return parent;
        }
        Path embedded = extractEmbedded(modelId);
        if (embedded != null) {
            return embedded;
        }
        Path external = ModelRegistry.findExternalDirectory(modelId);
        if (external != null) {
            return Files.isDirectory(external) ? external : external.getParent();
        }
        Path resolved = ModelRegistry.resolveModelPath(modelId);
        if (resolved != null) {
            return Files.isDirectory(resolved) ? resolved : resolved.getParent();
        }
        throw new IllegalStateException("审核模型未就绪: " + modelId
                + "（可设置 -Dmoderation.model.dir 指向包含 model.onnx + tokenizer.json 的目录）");
    }

    /**
     * 从 classpath 提取嵌入式模型（models-parent 的 models-onnx-* jar）。
     *
     * @param modelId 模型标识
     * @return 提取后的目录；资源不存在时返回 null
     */
    private static synchronized Path extractEmbedded(String modelId) {
        try {
            String safe = modelId.replaceAll("[^A-Za-z0-9._-]", "_");
            Path cache = Path.of(System.getProperty("java.io.tmpdir"), "chua-embedded-models", "moderation", safe);
            if (Files.isRegularFile(cache.resolve("model.onnx"))) {
                return cache;
            }
            Files.createDirectories(cache);
            NativeLoader.of("moderation-" + modelId)
                    .from(ToxicBertTranslator.class.getClassLoader())
                    .basePath("nlp/moderation/" + modelId + "/")
                    .toTarget(cache)
                    .glob("*")
                    .withMd5(false)
                    .extractOnly(true)
                    .load();
            return Files.isRegularFile(cache.resolve("model.onnx")) ? cache : null;
        } catch (Throwable ignore) {
            // 嵌入式模型不是必装项：资源缺失时回落系统属性 / 注册表
            return null;
        }
    }

    /**
     * 从 config.json 读取 id2label。
     *
     * @param config 配置路径
     * @return 标签表；读取失败回退默认标签
     */
    private static String[] readLabels(Path config) {
        if (!Files.isRegularFile(config)) {
            return DEFAULT_LABELS;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(config.toFile());
            JsonNode id2label = root.get("id2label");
            if (id2label == null || !id2label.isObject()) {
                return DEFAULT_LABELS;
            }
            Map<Integer, String> ordered = new LinkedHashMap<>();
            id2label.fields().forEachRemaining(entry -> {
                try {
                    ordered.put(Integer.parseInt(entry.getKey()), entry.getValue().asText());
                } catch (NumberFormatException ignored) {
                    // 非数字键跳过
                }
            });
            if (ordered.isEmpty()) {
                return DEFAULT_LABELS;
            }
            String[] result = new String[ordered.size()];
            for (Map.Entry<Integer, String> entry : ordered.entrySet()) {
                if (entry.getKey() >= 0 && entry.getKey() < result.length) {
                    result[entry.getKey()] = entry.getValue();
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("[Moderation] 读取 config.json 标签失败，回退默认标签: {}", e.getMessage());
            return DEFAULT_LABELS;
        }
    }

    /**
     * 审核文本，返回各分类概率。
     *
     * @param text 文本
     * @return 概率数组，与 {@link #labels()} 对齐
     */
    @Override
    public float[] translate(String text) {
        try {
            prepare();
            Encoding encoding = tokenizer.encode(text == null ? "" : text);
            long[] ids = encoding.getIds();
            long[] mask = encoding.getAttentionMask();
            return scores(ids, mask);
        } catch (Exception e) {
            throw new RuntimeException("[Moderation] 推理失败: " + e.getMessage(), e);
        }
    }

    /**
     * 执行一次前向并 sigmoid。
     *
     * @param ids  输入 token
     * @param mask attention mask
     * @return 概率数组
     * @throws Exception 推理异常
     */
    private float[] scores(long[] ids, long[] mask) throws Exception {
        int seqLen = Math.min(ids.length, DEFAULT_MAX_LEN);
        long[] idsTrim = new long[seqLen];
        long[] maskTrim = new long[seqLen];
        System.arraycopy(ids, 0, idsTrim, 0, seqLen);
        System.arraycopy(mask, 0, maskTrim, 0, seqLen);
        long[] shape = new long[]{1, seqLen};
        try (OnnxTensor idsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(idsTrim), shape);
             OnnxTensor maskTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(maskTrim), shape)) {
            Map<String, OnnxTensor> inputs = new LinkedHashMap<>();
            inputs.put("input_ids", idsTensor);
            inputs.put("attention_mask", maskTensor);
            OnnxTensor typeTensor = null;
            if (inputNames.contains("token_type_ids")) {
                typeTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(new long[seqLen]), shape);
                inputs.put("token_type_ids", typeTensor);
            }
            try (OrtSession.Result result = session.run(inputs)) {
                float[] logits = firstLogits(result);
                float[] probs = new float[logits.length];
                for (int i = 0; i < logits.length; i++) {
                    probs[i] = sigmoid(logits[i]);
                }
                return probs;
            } finally {
                if (typeTensor != null) {
                    typeTensor.close();
                }
            }
        }
    }

    /**
     * 读取输出 logits。
     *
     * @param result 推理结果
     * @return 一维 logits
     */
    private static float[] firstLogits(OrtSession.Result result) throws OrtException {
        for (Map.Entry<String, OnnxValue> entry : result) {
            Object value = entry.getValue().getValue();
            if (value instanceof float[][] v && v.length > 0) {
                return v[0];
            }
            if (value instanceof float[][][] v && v.length > 0 && v[0].length > 0) {
                return v[0][0];
            }
            if (value instanceof float[] v) {
                return v;
            }
        }
        return new float[0];
    }

    /**
     * sigmoid。
     *
     * @param x 输入
     * @return [0,1]
     */
    private static float sigmoid(float x) {
        return (float) (1d / (1d + Math.exp(-x)));
    }

    /**
     * 关闭 ONNX 会话。
     */
    public synchronized void close() {
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception e) {
            log.debug("[Moderation] 关闭会话失败: {}", e.getMessage());
        }
        session = null;
        if (tokenizer != null) {
            tokenizer.close();
            tokenizer = null;
        }
        inputNames = null;
        env = null;
    }
}
