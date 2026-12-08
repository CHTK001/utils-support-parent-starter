package com.chua.deeplearning.support.onnx.rerank;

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
import lombok.extern.slf4j.Slf4j;

import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * BGE Reranker 交叉编码翻译器（ONNX）。
 *
 * <p>输入「查询 + 文档」一对文本，输出相关性分数；兼容 BGE Reranker 与
 * MS MARCO MiniLM 等单输出交叉编码模型。查询与文档
 * 经 tokenizer 拼成一对（[CLS] q [SEP] d [SEP]），单次前向得到 1 个 logit
 * （sigmoid）或 2 个 logit（softmax 取正类）。</p>
 *
 * <p>模型目录解析顺序：系统属性 {@code rerank.model.dir} → 模型注册表外部目录 →
 * 模型注册表下载缓存。目录内需有 {@code model.onnx} 与 {@code tokenizer.json}。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
public class BgeRerankerTranslator implements ITranslator<String[], float[]>, AutoCloseable {

    /**
     * 默认模型标识（与注册表一致）。
     */
    public static final String MODEL_ID = "ms-marco-minilm-l6";

    /**
     * 默认最大序列长度。
     */
    private static final int DEFAULT_MAX_LEN = 512;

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
     * 用于解析模型目录的模型标识（可由系统属性覆盖目录）。
     */
    private final String modelId;

    /**
     * 默认构造：使用注册表模型 {@code bge-reranker-v2-m3}。
     */
    public BgeRerankerTranslator() {
        this(MODEL_ID);
    }

    /**
     * 指定模型标识构造。
     *
     * @param modelId 模型注册表标识
     */
    public BgeRerankerTranslator(String modelId) {
        this.modelId = modelId == null || modelId.isBlank() ? MODEL_ID : modelId.trim();
    }

    /**
     * 翻译器名称。
     *
     * @return 模型标识
     */
    @Override
    public String name() {
        return modelId;
    }

    /**
     * 加载模型与分词器。
     *
     * @throws Exception 模型缺失或加载失败
     */
    private synchronized void prepare() throws Exception {
        if (session != null) {
            return;
        }
        Path dir = resolveModelDir();
        Path model = dir.resolve("model.onnx");
        Path tk = dir.resolve("tokenizer.json");
        if (!Files.isRegularFile(model) || !Files.isRegularFile(tk)) {
            throw new IllegalStateException("重排模型目录缺少 model.onnx / tokenizer.json: " + dir);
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
        log.info("[Rerank] ONNX 已加载: {} inputs={}", model, inputNames);
    }

    /**
     * 解析模型目录。
     *
     * @return 模型目录
     */
    private Path resolveModelDir() {
        String explicit = System.getProperty("rerank.model.dir");
        if (explicit != null && !explicit.isBlank()) {
            Path path = Path.of(explicit.trim());
            if (Files.isDirectory(path)) {
                return path;
            }
            Path parent = path.getParent();
            if (parent == null) {
                throw new IllegalStateException("重排模型目录无效: " + explicit
                        + "（-Drerank.model.dir 需指向包含 model.onnx + tokenizer.json 的目录或文件路径）");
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
        throw new IllegalStateException("重排模型未就绪: " + modelId
                + "（可设置 -Drerank.model.dir 指向包含 model.onnx + tokenizer.json 的目录）");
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
            Path cache = Path.of(System.getProperty("java.io.tmpdir"), "chua-embedded-models", "rerank", safe);
            if (Files.isRegularFile(cache.resolve("model.onnx"))) {
                return cache;
            }
            Files.createDirectories(cache);
            NativeLoader.of("rerank-" + modelId)
                    .from(BgeRerankerTranslator.class.getClassLoader())
                    .basePath("nlp/rerank/" + modelId + "/")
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
     * 对一对文本打分。
     *
     * @param input 长度为 2 的数组：[查询, 文档]
     * @return 相关性分数 [0,1]
     */
    @Override
    public float[] translate(String[] input) {
        if (input == null || input.length < 2) {
            throw new IllegalArgumentException("重排输入必须是 [查询, 文档] 两段文本");
        }
        try {
            prepare();
            Encoding encoding = tokenizer.encode(input[0], input[1]);
            long[] ids = encoding.getIds();
            long[] mask = encoding.getAttentionMask();
            return new float[]{score(ids, mask)};
        } catch (Exception e) {
            throw new RuntimeException("[Rerank] 打分失败: " + e.getMessage(), e);
        }
    }

    /**
     * 执行一次前向并返回正类分数。
     *
     * @param ids  输入 token
     * @param mask attention mask
     * @return 分数 [0,1]
     * @throws Exception 推理异常
     */
    private float score(long[] ids, long[] mask) throws Exception {
        int seqLen = Math.min(ids.length, DEFAULT_MAX_LEN);
        long[] idsTrim = new long[seqLen];
        long[] maskTrim = new long[seqLen];
        System.arraycopy(ids, 0, idsTrim, 0, seqLen);
        System.arraycopy(mask, 0, maskTrim, 0, seqLen);
        long[] shape = new long[]{1, seqLen};
        try (OnnxTensor idsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(idsTrim), shape);
             OnnxTensor maskTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(maskTrim), shape)) {
            Map<String, OnnxTensor> inputs = new java.util.LinkedHashMap<>();
            inputs.put("input_ids", idsTensor);
            inputs.put("attention_mask", maskTensor);
            if (inputNames.contains("token_type_ids")) {
                long[] typeIds = new long[seqLen];
                inputs.put("token_type_ids", OnnxTensor.createTensor(env, LongBuffer.wrap(typeIds), shape));
            }
            try (OrtSession.Result result = session.run(inputs)) {
                float[] logits = firstLogits(result);
                if (logits.length == 0) {
                    throw new IllegalStateException("重排模型未输出 logits");
                }
                if (logits.length == 1) {
                    return sigmoid(logits[0]);
                }
                // 两类：正类为下标 1
                double max = Math.max(logits[0], logits[1]);
                double exp0 = Math.exp(logits[0] - max);
                double exp1 = Math.exp(logits[1] - max);
                return (float) (exp1 / (exp0 + exp1));
            } finally {
                if (inputs.get("token_type_ids") != null) {
                    inputs.get("token_type_ids").close();
                }
            }
        }
    }

    /**
     * 读取输出中的 logits 数组。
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
            log.debug("[Rerank] 关闭会话失败: {}", e.getMessage());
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
