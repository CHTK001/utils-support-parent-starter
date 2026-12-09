package com.chua.deeplearning.support.onnx.embedding.openembed;

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.NativeLoader;
import com.chua.deeplearning.support.translator.ITranslator;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * OpenEmbed-0.8B 多模态嵌入 Translator（文本分支，ORT 原生 + HuggingFace Tokenizer）。
 *
 * <p>模型为 {@code UCSC-VLAA/OpenEmbed-0.8B}：Qwen3.5-0.8B-Base 微调而来的多模态嵌入模型，
 * 输出 1024 维 L2 归一化向量。官方未发布 ONNX，本仓库使用的 {@code model.onnx} 由官方
 * safetensors 导出（见 utils-support-models-onnx-openembed-0.8b 的导出说明），
 * 池化（取 attention_mask 末位 token）与 L2 归一化已写入计算图，Java 侧只取输出第一行。</p>
 *
 * <p><b>输入格式（官方 chat template 原文）</b>：单条 user 消息、无 system；
 * 文本为 {@code instruction + " " + text}。渲染结果
 * {@code <|im_start|>user\n{text}<|im_end|>} 之后由 tokenizer 的 post-processor 追加
 * {@code <embedding>}，向量取该 token 的末位隐状态。</p>
 *
 * <p><b>资源加载</b>：模型与 tokenizer 由 {@code utils-support-models-onnx-openembed-0.8b}
 * jar 提供，经 {@link NativeLoader} 解压到临时目录。资源缺失时明确报「未就绪」，
 * 不下载、不伪造向量。</p>
 *
 * <p><b>图像分支</b>：当前导出的图不含视觉塔，{@link OpenEmbedInput#imageData()} 非空时
 * 抛 {@link UnsupportedOperationException}，不使用文本分支冒充图像向量。</p>
 *
 * @author CH
 * @since 4.0.0.43
 */
@Slf4j
public class OpenEmbedEmbeddingTranslator implements ITranslator<Object, float[]>, AutoCloseable {

    /**
     * jar 内资源目录
     */
    public static final String CLASSPATH_BASE = "nlp/embedding/openembed-0.8b/";

    /**
     * 模型文件名
     */
    public static final String MODEL_FILE = "model.onnx";

    /**
     * 分词器文件名
     */
    public static final String TOKENIZER_FILE = "tokenizer.json";

    /**
     * 默认最大序列长度。
     *
     * <p>OpenEmbed 的有效信息集中在序列末尾（末位 token 池化），超长输入按「截头保尾」
     * 处理，因此该值只是安全上限，不决定保留哪一段。</p>
     */
    public static final int DEFAULT_MAX_LEN = 512;

    /**
     * 模型输出维度
     */
    public static final int EMBEDDING_DIM = 1024;

    /**
     * pad token id：tokenizer_config.json 的 {@code pad_token = <|endoftext|>}（id 248044）。
     * 用于把静态图输入补齐到 {@link #DEFAULT_MAX_LEN}；启动时用分词器校验一次。
     */
    public static final long PAD_TOKEN_ID = 248044L;

    /**
     * 实际使用的 pad token id（启动校验后可覆盖）
     */
    private long padTokenId = PAD_TOKEN_ID;

    /**
     * ONNX 运行时环境
     */
    private OrtEnvironment ortEnv;

    /**
     * ONNX 会话
     */
    private OrtSession session;

    /**
     * 分词器
     */
    private HuggingFaceTokenizer tokenizer;

    /**
     * 解压后的模型目录
     */
    private Path modelDir;

    /**
     * registry 注入的模型路径（可为 jar 内相对路径或本地绝对路径）
     */
    private String modelPath;

    /**
     * 是否已加载
     */
    private volatile boolean loaded;

    /**
     * registry 通过反射注入模型路径。
     *
     * @param modelPath 模型路径（jar 内相对路径或本地绝对路径）
     */
    public void setModelPath(String modelPath) {
        this.modelPath = modelPath;
    }

    /**
     * 名称
     */
    @Override
    public String name() {
        return "openembed-0.8b";
    }

    /**
     * 执行嵌入。
     *
     * @param input {@link OpenEmbedInput} 或纯文本 {@link String}
     * @return 1024 维 L2 归一化向量
     */
    @Override
    public float[] translate(Object input) {
        String text;
        String instruction = null;
        if (input instanceof OpenEmbedInput oe) {
            if (oe.imageData() != null) {
                throw new UnsupportedOperationException(
                        "OpenEmbed 当前只导出文本分支（无视觉塔），不支持图像输入");
            }
            text = oe.text();
            instruction = oe.instruction();
        } else if (input instanceof String s) {
            text = s;
        } else {
            throw new IllegalArgumentException(
                    "OpenEmbed 输入只接受 OpenEmbedInput 或 String，实际: "
                            + (input == null ? "null" : input.getClass().getName()));
        }
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("OpenEmbed 文本输入不能为空");
        }
        try {
            prepare();
            return embed(buildPrompt(text, instruction));
        } catch (Exception e) {
            throw new RuntimeException("[openembed-0.8b] embedding failed: " + e.getMessage(), e);
        }
    }

    /**
     * 按官方 chat template 构造纯文本输入串。
     *
     * <p>模板原文渲染结果为 {@code <|im_start|>user\n{content}<|im_end|>}，content 为
     * {@code instruction + " " + text}；官方 tokenizer 的 post-processor 随后追加
     * {@code <embedding>}。这里显式拼上 {@code <embedding>} 并关闭 tokenizer 自动
     * special token（见 {@link #prepare()}），避免依赖该库默认是否重复追加。</p>
     *
     * @param text        文本
     * @param instruction 可选任务指令
     * @return 渲染后的完整输入串
     */
    static String buildPrompt(String text, String instruction) {
        String content = (instruction == null || instruction.isBlank())
                ? text
                : instruction.trim() + " " + text;
        return "<|im_start|>user\n" + content + "<|im_end|><embedding>";
    }

    /**
     * 加载模型与分词器（首次调用时执行）。
     *
     * @throws Exception 加载异常
     */
    private synchronized void prepare() throws Exception {
        if (loaded) {
            return;
        }
        Path dir = resolveModelDir();
        Path model = dir.resolve(MODEL_FILE);
        Path tk = dir.resolve(TOKENIZER_FILE);
        if (!Files.isRegularFile(model)) {
            throw new IllegalStateException("OpenEmbed 模型未就绪：缺少 " + MODEL_FILE
                    + "（应由 utils-support-models-onnx-openembed-0.8b 资源 jar 提供）");
        }
        if (!Files.isRegularFile(tk)) {
            throw new IllegalStateException("OpenEmbed 分词器未就绪：缺少 " + TOKENIZER_FILE
                    + "（应由 utils-support-models-onnx-openembed-0.8b 资源 jar 提供）");
        }
        createSession(model.toString());
        this.tokenizer = HuggingFaceTokenizer.builder()
                .optTokenizerPath(tk)
                .optPadding(false)
                .optTruncation(false)
                .optAddSpecialTokens(false)
                .optMaxLength(DEFAULT_MAX_LEN)
                .build();
        // 校验 pad token 与词表一致，避免补齐令牌错位
        long[] padProbe = this.tokenizer.encode("<|endoftext|>").getIds();
        if (padProbe.length != 1 || padProbe[0] != PAD_TOKEN_ID) {
            throw new IllegalStateException("OpenEmbed pad token 与词表不一致：<|endoftext|> -> "
                    + java.util.Arrays.toString(padProbe) + "，期望 [" + PAD_TOKEN_ID + "]");
        }
        this.padTokenId = PAD_TOKEN_ID;
        this.modelDir = dir;
        this.loaded = true;
        log.info("[OpenEmbed] ONNX loaded: {}", model);
    }

    /**
     * 解析模型目录。
     *
     * <p>优先使用 registry 注入的路径；注入值若指向 jar 内资源（非文件系统路径）或为空，
     * 则从 classpath 解压。解压目标按 jar 内资源 md5 去重，重复调用不会重复拷贝。</p>
     *
     * @return 模型目录
     * @throws IOException 解压异常
     */
    private Path resolveModelDir() throws IOException {
        if (modelPath != null && !modelPath.isBlank()) {
            Path p = Path.of(modelPath);
            if (Files.isRegularFile(p)) {
                Path parent = p.getParent();
                if (parent != null && Files.isRegularFile(parent.resolve(TOKENIZER_FILE))) {
                    return parent;
                }
            }
            if (Files.isDirectory(p) && Files.isRegularFile(p.resolve(MODEL_FILE))) {
                return p;
            }
        }
        Path tmpDir = Files.createTempDirectory("openembed-onnx-");
        tmpDir.toFile().deleteOnExit();
        Path dir = tmpDir.resolve("openembed");
        Files.createDirectories(dir);
        try {
            NativeLoader.of("openembed-0.8b")
                    .from(OpenEmbedEmbeddingTranslator.class.getClassLoader())
                    .basePath(CLASSPATH_BASE)
                    .toTarget(dir)
                    .glob("*")
                    .withMd5(true)
                    .extractOnly(true)
                    .load();
        } catch (UnsatisfiedLinkError e) {
            throw new IOException("OpenEmbed 资源未就绪：classpath 下缺少 " + CLASSPATH_BASE
                    + "（应由 utils-support-models-onnx-openembed-0.8b 资源 jar 提供）", e);
        }
        return dir;
    }

    /**
     * 创建 ONNX 会话。
     *
     * @param path 模型路径
     * @throws IOException 异常
     */
    private void createSession(String path) throws IOException {
        try {
            this.ortEnv = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setIntraOpNumThreads(Math.min(8, Runtime.getRuntime().availableProcessors()));
            this.session = ortEnv.createSession(path, opts);
        } catch (Exception e) {
            throw new IOException("Failed to create ORT session for OpenEmbed: " + e.getMessage(), e);
        }
    }

    /**
     * 编码并推理。
     *
     * <p>导出的 ONNX 图是<b>固定 seq=512</b> 的静态图（Qwen3.5 混合线性注意力含
     * 数据相关的循环展开，动态 seq 轴无法泛化）。因此这里统一把序列整理到
     * {@link #DEFAULT_MAX_LEN}：超长按「截头保尾」保留末尾 {@code <embedding>}，
     * 不足则右侧用 pad token 补齐（官方口径：保留默认右填充，取最后一个非 pad 位置）。</p>
     *
     * @param prompt 渲染后的输入串
     * @return 1024 维向量
     * @throws Exception 推理异常
     */
    private float[] embed(String prompt) throws Exception {
        var encoding = tokenizer.encode(prompt);
        long[] rawIds = encoding.getIds();
        long[] rawMask = encoding.getAttentionMask();

        long[] ids = new long[DEFAULT_MAX_LEN];
        long[] mask = new long[DEFAULT_MAX_LEN];
        if (rawIds.length > DEFAULT_MAX_LEN) {
            // 截头保尾：保留末尾 <embedding> 及其上下文，末位 token 池化语义才成立
            int from = rawIds.length - DEFAULT_MAX_LEN;
            System.arraycopy(rawIds, from, ids, 0, DEFAULT_MAX_LEN);
            System.arraycopy(rawMask, from, mask, 0, DEFAULT_MAX_LEN);
        } else {
            System.arraycopy(rawIds, 0, ids, 0, rawIds.length);
            System.arraycopy(rawMask, 0, mask, 0, rawMask.length);
            // 右侧补 pad token（attention_mask 置 0），池化按 mask 末位取 <embedding>
            for (int i = rawIds.length; i < DEFAULT_MAX_LEN; i++) {
                ids[i] = padTokenId;
                mask[i] = 0L;
            }
        }

        long[] shape = new long[]{1, DEFAULT_MAX_LEN};
        try (OnnxTensor idsTensor = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(ids), shape);
             OnnxTensor maskTensor = OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(mask), shape)) {
            Map<String, OnnxTensor> inputs = Wraps.map();
            inputs.put("input_ids", idsTensor);
            inputs.put("attention_mask", maskTensor);
            try (OrtSession.Result result = session.run(inputs)) {
                for (Map.Entry<String, OnnxValue> entry : result) {
                    if (!(entry.getValue().getValue() instanceof float[][] pooled)) {
                        continue;
                    }
                    if (pooled.length == 0 || pooled[0].length != EMBEDDING_DIM) {
                        throw new IOException("OpenEmbed 输出维度异常: "
                                + (pooled.length == 0 ? "empty" : String.valueOf(pooled[0].length)));
                    }
                    return pooled[0];
                }
                throw new IOException("OpenEmbed 输出格式不识别（期望 float[1][1024]）");
            }
        }
    }

    /**
     * 关闭底层 ONNX 会话与分词器。
     */
    @Override
    public synchronized void close() {
        try {
            if (session != null) {
                session.close();
            }
        } catch (Exception e) {
            log.debug("[OpenEmbed] 关闭模型会话失败: {}", e.getMessage());
        }
        if (tokenizer != null) {
            tokenizer.close();
            tokenizer = null;
        }
        session = null;
        ortEnv = null;
        loaded = false;
    }
}
