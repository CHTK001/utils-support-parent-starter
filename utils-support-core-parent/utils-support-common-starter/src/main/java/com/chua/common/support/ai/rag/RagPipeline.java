package com.chua.common.support.ai.rag;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.embedding.EmbeddingClient;
import com.chua.common.support.ai.rerank.RerankClient;
import com.chua.common.support.ai.rerank.RerankResult;
import com.chua.common.support.ai.splitter.TextChunk;
import com.chua.common.support.ai.splitter.TextSplitter;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.file.txtractor.TextExtractor;
import com.chua.common.support.task.pipeline.builder.PipelineBuilder;
import com.chua.common.support.task.pipeline.core.Pipeline;
import com.chua.common.support.task.pipeline.core.PipelineContext;
import com.chua.common.support.utils.CollectionUtils;
import com.chua.common.support.utils.MathUtils;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.vector.Vector;
import com.chua.common.support.vector.VectorStorage;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * RAG 检索增强生成管道：将文档入库（保存→抽取→分块→嵌入→存储）与
 * 查询（嵌入→检索→过滤→生成）编排为 Pipeline 通用管线执行。
 *
 * <p>实现 {@link RagClient} 接口，供 Spring 配置层或独立 main 直接调用。
 * 图片文件走 OCR 提取器（由 {@link RagClientSetting#textExtractor} 注入，读取方法由 Lombok 生成），
 * 非图片文件按扩展名经 {@link com.chua.common.support.file.txtractor.TextExtractor#auto}
 * 自动分发提取。向量存储支持任意 {@link VectorStorage} 实现
 * （内存、jvector、pgvector 等）。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class RagPipeline implements RagClient {

    /**
     * 节点：保存上传文件
     */
    private static final String NODE_SAVE = "save";
    /**
     * 节点：文本抽取
     */
    private static final String NODE_EXTRACT = "extract";
    /**
     * 节点：文本分块
     */
    private static final String NODE_SPLIT = "split";
    /**
     * 节点：向量化嵌入
     */
    private static final String NODE_EMBED = "embed";
    /**
     * 节点：向量存储（已合并入 embed 节点，保留常量）
     */
    private static final String NODE_STORE = "store";
    /**
     * 节点：结果收集
     */
    private static final String NODE_COLLECT = "collect";
    /**
     * 节点：结束
     */
    private static final String NODE_END = "end";
    /**
     * 节点：查询向量化
     */
    private static final String NODE_EMBED_QUERY = "embedQuery";
    /**
     * 节点：向量检索
     */
    private static final String NODE_SEARCH = "search";
    /**
     * 节点：相似度过滤
     */
    private static final String NODE_FILTER = "filter";
    /**
     * 节点：重排（可选）
     */
    private static final String NODE_RERANK = "rerank";
    /**
     * 节点：模型生成回答
     */
    private static final String NODE_GENERATE = "generate";

    /**
     * 上传文件子目录名
     */
    private static final String UPLOAD_FILES_SUBDIR = "files";
    /**
     * 分块内容缓存文件名（uploadDir 下）。进程重启后据此恢复检索引用所需的原文——
     * jvector 等向量库的落盘格式不含 metadata，只存 id+向量，内容必须另行持久化。
     */
    private static final String CHUNK_CONTENT_CACHE_FILE = "chunk-content-cache.tsv";
    /**
     * 文档登记表文件名（uploadDir 下）。此前登记表只存在于进程内存，重启后
     * {@link #listDocuments} 返回空表，知识库页会把已索引文件全部显示成「待重建索引」；
     * 这里落盘以便重启后恢复。
     */
    private static final String DOCUMENTS_DB_FILE = "documents.json";
    /**
     * 文档登记表 JSON 映射器（线程安全，仅用于读写 documents.json）
     */
    private static final ObjectMapper DOCUMENTS_MAPPER = new ObjectMapper();
    /**
     * 文档登记表反序列化类型
     */
    private static final TypeReference<List<RagDocument>> DOCUMENT_LIST_TYPE = new TypeReference<>() {
    };
    /**
     * 向量元数据键：分块原文
     */
    private static final String META_CONTENT = "content";
    /**
     * 向量元数据键：文档 ID
     */
    private static final String META_DOC_ID = "docId";
    /**
     * 向量元数据键：文件名
     */
    private static final String META_FILE_NAME = "fileName";
    /**
     * 向量元数据键：文件类型（扩展名）
     */
    private static final String META_FILE_TYPE = "fileType";
    /**
     * 向量元数据键：分块序号
     */
    private static final String META_CHUNK_INDEX = "chunkIndex";
    /**
     * 文档 ID 与分块序号的拼接分隔符
     */
    private static final String FILE_NAME_SEPARATOR = "_";
    /**
     * 多段上下文的段落分隔符
     */
    private static final String PARAGRAPH_BREAK = "\n\n";
    /**
     * 生成提示词的上下文头部
     */
    private static final String CONTEXT_HEADER = "基于以下上下文回答问题。\n\n上下文:";
    /**
     * 生成提示词的问题前缀
     */
    private static final String QUESTION_PREFIX = "\n\n问题: ";
    /**
     * 生成提示词末尾的引用格式说明（要求模型在回答中标注来源编号）
     */
    private static final String CITATION_HINT =
            "\n\n请基于以上编号来源回答，在引用某来源时在句末标注 [编号]，例如 [1][3]。";
    /**
     * 文档处理状态：就绪
     */
    private static final String STATUS_READY = "READY";
    /**
     * 文档处理状态：处理中
     */
    private static final String STATUS_PROCESSING = "PROCESSING";
    /**
     * UUID 字符串中的短横线
     */
    private static final String UUID_DASH = "-";
    /**
     * 空字符串常量
     */
    private static final String EMPTY = "";
    /**
     * 无匹配提取器时跳过 UTF-8 解码的文件大小上限（1MB）
     */
    private static final int MAX_TEXT_EXTRACT_BYTES = 1_048_576;
    /**
     * Pipeline 上下文中 RAG 上下文的属性键
     */
    private static final String RAG_CTX_KEY = "rag";

    /**
     * RAG 客户端配置（含嵌入、分块、向量存储等组件引用）
     */
    private final RagClientSetting setting;
    /**
     * 向量存储，负责分块向量的增删与检索
     */
    private final VectorStorage vectorStorage;
    /**
     * 文本分块器，将抽取文本切分为若干分块
     */
    private final TextSplitter textSplitter;
    /**
     * 向量服务（嵌入客户端的适配层）
     */
    private final VectorService vectorService;
    /**
     * 上传文件提供者（本地落盘实现）
     */
    private final UploadProvider uploadProvider;
    /**
     * 上传根目录
     */
    private final Path uploadDir;
    /**
     * 上传文件子目录（uploadDir/files）
     */
    private final Path filesDir;
    /**
     * 文档登记表落盘路径（uploadDir/documents.json）
     */
    private final Path documentsDbPath;
    /**
     * 已入库文档元数据列表（线程安全，按入库顺序追加）
     */
    private final List<RagDocument> documents;
    /**
     * 分块内容缓存：chunkId（docId_chunkIndex）→ 分块文本。
     * jvector ON_DISK 等向量库不返回 metadata.content，检索后需从此缓存回读原文。
     */
    private final Map<String, String> chunkContentCache;
    /**
     * 查询返回的 TopK 数量（可热更新）
     */
    private volatile int topK;
    /**
     * 查询相似度阈值（可热更新）
     */
    private volatile double similarityThreshold;
    /**
     * 可选重排客户端（可热更新）；null 表示不重排
     */
    private volatile RerankClient rerankClient;
    /**
     * 重排后保留条数；<=0 表示保留全部
     */
    private volatile int rerankTopN;
    /**
     * 入库管线实例（保存→抽取→分块→嵌入→收集）
     */
    private final Pipeline ingestPipeline;
    /**
     * 查询管线实例（嵌入→检索→过滤→生成→收集）
     */
    private final Pipeline queryPipeline;

    /**
     * 构造 RAG 管道并初始化文件目录与两条管线。
     *
     * @param setting RAG 客户端配置，不能为 null，必须包含嵌入客户端、分块器、向量存储与上传目录
     * @throws RuntimeException 当创建上传目录失败时抛出
     */
    public RagPipeline(RagClientSetting setting) {
        this.setting = setting;
        this.vectorStorage = setting.getVectorStorage();
        this.textSplitter = setting.getTextSplitter();
        this.vectorService = VectorService.from(setting.getEmbeddingClient());
        this.topK = setting.getTopK();
        this.similarityThreshold = setting.getSimilarityThreshold();
        this.rerankClient = setting.getRerankClient();
        this.rerankTopN = setting.getRerankTopN();
        this.uploadProvider = new LocalFileUploadProvider(setting.getUploadDir());
        this.uploadDir = Path.of(setting.getUploadDir());
        this.filesDir = this.uploadDir.resolve(UPLOAD_FILES_SUBDIR);
        this.documentsDbPath = this.uploadDir.resolve(DOCUMENTS_DB_FILE);
        try {
            Files.createDirectories(this.filesDir);
        } catch (IOException e) {
            throw new RuntimeException("创建上传目录失败: " + e.getMessage(), e);
        }
        this.documents = new CopyOnWriteArrayList<>();
        this.chunkContentCache = new ConcurrentHashMap<>();
        loadChunkContentCache();
        loadDocuments();
        this.ingestPipeline = buildIngestPipeline();
        this.queryPipeline = buildQueryPipeline();
        log.info("[RagPipeline] 初始化完成, uploadDir={}", setting.getUploadDir());
    }

    /**
     * 创建 RAG 管道构建器。
     *
     * @return Builder 实例，不为 null
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 构建入库管线（保存→抽取→分块→嵌入→收集→结束）。
     *
     * @return 入库 Pipeline 实例，不为 null
     */
    private Pipeline buildIngestPipeline() {
        return PipelineBuilder.newBuilder("rag-ingest")
                .task(NODE_SAVE, ctx -> {
                    RagContext rc = current(ctx);
                    if (rc.data() == null) {
                        rc.currentError("文件内容为空");
                        return null;
                    }
                    try {
                        String fileId = uploadProvider.upload(rc.docId(), rc.fileName(), rc.data());
                        rc.currentFileId(fileId);
                    } catch (Exception e) {
                        rc.currentError("上传失败: " + e.getMessage());
                    }
                    return null;
                }).taskEnd()
                .decision("hasFile", rc -> {
                    RagContext ctx = current(rc);
                    return ctx.currentError() != null ? NODE_COLLECT : null;
                })
                .task(NODE_EXTRACT, ctx -> {
                    RagContext rc = current(ctx);
                    try {
                        byte[] fileData = uploadProvider.read(rc.currentFileId());
                        String text = extractText(fileData, rc.fileName());
                        rc.currentText(text);
                    } catch (Exception e) {
                        rc.currentError("提取文本失败: " + e.getMessage());
                    }
                    return null;
                }).taskEnd()
                .decision("hasText", rc -> {
                    RagContext ctx = current(rc);
                    return ctx.currentError() != null || StringUtils.isBlank(ctx.currentText()) ? NODE_COLLECT : null;
                })
                .task(NODE_SPLIT, ctx -> {
                    RagContext rc = current(ctx);
                    try {
                        // 优先用本次调用传入的分片器（按知识库自定义大小/重叠），
                        // 没有才回落到全局那个
                        TextSplitter use = rc.splitter() != null ? rc.splitter() : textSplitter;
                        List<TextChunk> chunks = use.split(rc.currentText());
                        rc.currentChunks(chunks);
                    } catch (Exception e) {
                        rc.currentError("分块失败: " + e.getMessage());
                    }
                    return null;
                }).taskEnd()
                .decision("hasChunks", rc -> {
                    RagContext ctx = current(rc);
                    return ctx.currentChunks() == null || ctx.currentChunks().isEmpty() ? NODE_COLLECT : null;
                })
                .task(NODE_EMBED, ctx -> {
                    RagContext rc = current(ctx);
                    try {
                        int count = embedAndStore(rc);
                        rc.currentChunkCount(count);
                    } catch (Exception e) {
                        rc.currentError("向量化失败: " + e.getMessage());
                    }
                    return null;
                }).taskEnd()
                .task(NODE_COLLECT, ctx -> {
                    RagContext rc = current(ctx);
                    RagDocument doc;
                    if (rc.currentError() != null) {
                        doc = RagDocument.processing(rc.docId(), rc.fileName(), rc.fileType(),
                                rc.data() != null ? rc.data().length : 0)
                                .withError(rc.currentError());
                    } else if (StringUtils.isBlank(rc.currentText())) {
                        doc = RagDocument.processing(rc.docId(), rc.fileName(), rc.fileType(),
                                rc.data() != null ? rc.data().length : 0)
                                .withError("提取文本为空");
                    } else if (rc.currentChunks() == null || rc.currentChunks().isEmpty()) {
                        doc = RagDocument.processing(rc.docId(), rc.fileName(), rc.fileType(),
                                rc.data() != null ? rc.data().length : 0)
                                .withError("分块为空");
                    } else {
                        doc = RagDocument.processing(rc.docId(), rc.fileName(), rc.fileType(), rc.data().length)
                                .withChunkCount(rc.currentChunkCount());
                    }
                    documents.add(doc);
                    persistDocuments();
                    rc.currentDocument(doc);
                    return null;
                }).taskEnd()
                .task(NODE_END, ctx -> null)
                .end().taskEnd()
                .end(NODE_END)
                .build();
    }

    /**
     * 构建查询管线（嵌入→检索→过滤→生成→收集→结束）。
     *
     * @return 查询 Pipeline 实例，不为 null
     */
    private Pipeline buildQueryPipeline() {
        return PipelineBuilder.newBuilder("rag-query")
                .task(NODE_EMBED_QUERY, ctx -> {
                    RagContext rc = current(ctx);
                    float[] queryVector = vectorService.embed(rc.query());
                    rc.currentQueryVector(queryVector);
                    return null;
                }).taskEnd()
                .decision("hasVector", rc -> {
                    RagContext ctx = current(rc);
                    return ctx.currentQueryVector() == null ? NODE_COLLECT : null;
                })
                .task(NODE_SEARCH, ctx -> {
                    RagContext rc = current(ctx);
                    List<Vector> results = vectorStorage.search(rc.currentQueryVector(), rc.topK());
                    rc.currentResults(results);
                    return null;
                }).taskEnd()
                .task(NODE_FILTER, ctx -> {
                    RagContext rc = current(ctx);
                    List<RagResponse.Source> sources = filterSources(rc);
                    rc.currentSources(sources);
                    return null;
                }).taskEnd()
                .task(NODE_RERANK, ctx -> {
                    RagContext rc = current(ctx);
                    rc.currentSources(rerankSources(rc));
                    return null;
                }).taskEnd()
                .task(NODE_GENERATE, ctx -> {
                    RagContext rc = current(ctx);
                    // 纯检索场景：跳过 LLM 调用，来源已由 过滤 节点产出
                    if (rc.skipGenerate()) {
                        return null;
                    }
                    String prompt = buildPrompt(rc);
                    String answer = setting.getChatClient().chatSync(prompt);
                    rc.currentAnswer(answer);
                    return null;
                }).taskEnd()
                .task(NODE_COLLECT, ctx -> {
                    RagContext rc = current(ctx);
                    RagResponse response = new RagResponse(rc.currentAnswer(), rc.currentSources(), Map.of());
                    rc.currentResponse(response);
                    return null;
                }).taskEnd()
                .task(NODE_END, ctx -> null)
                .end().taskEnd()
                .end(NODE_END)
                .build();
    }

    /**
     * 从 Pipeline 上下文取出 RAG 上下文。
     *
     * @param ctx Pipeline 上下文，不能为 null
     * @return RAG 上下文，不为 null
     */
    private static RagContext current(PipelineContext<?> ctx) {
        return ctx.getAttribute(RAG_CTX_KEY);
    }

    /**
     * 将分块文本批量向量化并存入向量存储。
     * <p>批量嵌入失败时降级为逐个嵌入；单个分块嵌入失败时以空向量占位并跳过存储。</p>
     *
     * @param rc RAG 上下文，须已设置 docId/fileName/fileType/currentChunks
     * @return 实际入向量存储的分块数量（全部失败时抛异常，交由管线记为失败，避免假 READY）
     * @throws IllegalStateException 全部分块都没能生成向量时抛出
     */
    private int embedAndStore(RagContext rc) {
        List<TextChunk> chunks = rc.currentChunks();
        String[] texts = chunks.stream().map(TextChunk::text).toArray(String[]::new);
        float[][] vectors;
        try {
            vectors = vectorService.embedBatch(texts);
        } catch (Exception e) {
            log.warn("[RagPipeline] 批量向量化失败, 逐个向量化: {}", e.getMessage(), e);
            vectors = new float[texts.length][];
            for (int i = 0; i < texts.length; i++) {
                try {
                    vectors[i] = vectorService.embed(texts[i]);
                } catch (Exception ex) {
                    log.warn("[RagPipeline] 向量化第{}个分块失败: {}", i, ex.getMessage(), ex);
                    vectors[i] = new float[0];
                }
            }
        }
        int stored = 0;
        for (int i = 0; i < chunks.size(); i++) {
            if (vectors[i] != null && vectors[i].length > 0) {
                String chunkId = rc.docId() + FILE_NAME_SEPARATOR + chunks.get(i).index();
                // 向量元数据：固定 5 键结构，用 record 承载（规约八：固定结构数据禁用 Map）
                VectorChunkMeta meta = new VectorChunkMeta(
                        chunks.get(i).text(),
                        rc.docId(),
                        rc.fileName(),
                        rc.fileType(),
                        chunks.get(i).index());
                Map<String, Object> metadata = Wraps.map(8);
                metadata.put(META_CONTENT, meta.content());
                metadata.put(META_DOC_ID, meta.docId());
                metadata.put(META_FILE_NAME, meta.fileName());
                metadata.put(META_FILE_TYPE, meta.fileType());
                metadata.put(META_CHUNK_INDEX, meta.chunkIndex());
                vectorStorage.add(new Vector(chunkId, vectors[i], metadata));
                // 记录分块内容，供检索后回读（jvector 等向量库不返回 metadata）
                chunkContentCache.put(chunkId, meta.content());
                stored++;
            }
        }
        if (stored == 0) {
            // 一个分块都没拿到向量：不能把「没索引」当成功，否则文档状态会被置为 READY（已完成），
            // 而向量库里其实一条内容都没有，检索/问答必然空，用户无从判断。
            throw new IllegalStateException(
                    "向量化失败：0/" + chunks.size() + " 个分块生成向量，请检查默认 Embedding 模型");
        }
        if (stored < chunks.size()) {
            log.warn("[RagPipeline] 向量化部分失败: 成功 {}/{} 个分块", stored, chunks.size());
        }
        // 持久化：① 让向量索引落盘（jvector 等默认只在 rebuild 时写盘，仅 add 不落盘）；
        // ② 保存分块内容缓存。否则进程重启后内存索引与内容缓存全丢，历史文档检索不到
        // （实测表现为 /ask 无引用、回「无法回答」）。
        try {
            vectorStorage.rebuild();
        } catch (Exception e) {
            log.warn("[RagPipeline] 向量索引落盘失败（内存仍可用）: {}", e.getMessage(), e);
        }
        persistChunkContentCache();
        return stored;
    }

    /**
     * 过滤检索结果，按相似度阈值筛选并回读分块原文。
     * <p>向量库不返回 metadata.content 时（jvector ON_DISK 等），从 {@link #chunkContentCache}
     * 以 chunkId 回读分块原文；metadata 缺失时内容回退为空字符串。
     * 同时把 docId / fileName / fileType 透传到 {@link RagResponse.Source#metadata()}，
     * 供下游（如前端渲染来源图片、RagController 回读原图）使用。</p>
     *
     * @param rc RAG 上下文，须已设置 queryVector/threshold/currentResults
     * @return 过滤后的来源列表（非 null），无命中时返回空列表
     */
    private List<RagResponse.Source> filterSources(RagContext rc) {
        List<RagResponse.Source> sources = CollectionUtils.newArrayList();
        for (Vector v : rc.currentResults()) {
            if (v.data() == null || v.data().length == 0) {
                continue;
            }
            double score = MathUtils.cosineSimilarity(rc.currentQueryVector(), v.data());
            if (score < rc.threshold()) {
                continue;
            }
            // 优先取向量库 metadata；jvector ON_DISK 不返回 metadata.content 时，
            // 用 v.id() 从内存缓存 chunkContentCache 回读分块原文
            String chunkId = v.id();
            // jvector ON_DISK 等向量库返回的 metadata 可能是不可变 Map，
            // 统一拷贝为可变 Map 再增补 fileName/fileType/docId，避免 UnsupportedOperationException
            Map<String, Object> meta = v.metadata() != null
                    ? Wraps.map(v.metadata())
                    : Wraps.map(16);
            String docId = meta.containsKey(META_DOC_ID)
                    ? String.valueOf(meta.get(META_DOC_ID)) : docIdOfChunk(chunkId);
            String content = meta.containsKey(META_CONTENT)
                    ? String.valueOf(meta.get(META_CONTENT)) : chunkContentCache.get(chunkId);
            if (content == null) {
                content = EMPTY;
            }
            // 把入库时写入的 fileName / fileType 透传进 Source.metadata，
            // 供前端判断来源是否为图片并渲染缩略图
            if (meta.containsKey(META_FILE_NAME)) {
                meta.put(META_FILE_NAME, meta.get(META_FILE_NAME));
            }
            if (meta.containsKey(META_FILE_TYPE)) {
                meta.put(META_FILE_TYPE, meta.get(META_FILE_TYPE));
            }
            meta.put(META_DOC_ID, docId);
            // 标记来源是否为图片文件（前端据此渲染缩略图 / 预览原图）
            // fileType 是扩展名（不带点），拼上前缀后用 isImage 判定
            boolean isImageSource = isImage("." + String.valueOf(meta.getOrDefault(META_FILE_TYPE, EMPTY)));
            sources.add(new RagResponse.Source(docId, content, score, isImageSource, meta));
        }
        return sources;
    }

    /**
     * 构建发送给模型的生成提示词（系统提示 + 带引用编号的来源 + 问题 + 引用格式说明）。
     *
     * @param rc RAG 上下文，须已设置 query/currentSources
     * @return 完整提示词字符串，不为 null
     */
    private String buildPrompt(RagContext rc) {
        StringBuilder context = new StringBuilder();
        int n = 0;
        for (RagResponse.Source source : rc.currentSources()) {
            n++;
            // 每个来源带引用编号，模型在回答中用 [n] 标注依据
            context.append("[").append(n).append("] ")
                    .append(source.content()).append(PARAGRAPH_BREAK);
        }
        String prompt = CONTEXT_HEADER + context + QUESTION_PREFIX + rc.query() + CITATION_HINT;
        String systemPrompt = setting.getSystemPrompt();
        if (StringUtils.isNotBlank(systemPrompt)) {
            prompt = systemPrompt + PARAGRAPH_BREAK + prompt;
        }
        return prompt;
    }

    /**
     * 从分块 ID 反推所属文档 ID。
     *
     * <p>入库时 chunkId 按 {@code <docId>_<块号>} 拼接（见 {@link #NODE_SAVE} 后的分块节点）。
     * 向量库在检索时可能不回传 metadata（如 jvector ON_DISK），此时只能靠这个规则还原 docId，
     * 否则引用溯源会退化成一个无法定位文件的 chunkId。</p>
     *
     * <p>只有结尾是「下划线 + 纯数字」时才剥离；否则原样返回，
     * 避免把本身不以块号结尾的 docId 误截断。</p>
     *
     * @param chunkId 分块 ID，null 时返回空字符串
     * @return 反推出的文档 ID，无法反推时原样返回 chunkId
     */
    private String docIdOfChunk(String chunkId) {
        if (chunkId == null) {
            return EMPTY;
        }
        int sep = chunkId.lastIndexOf(FILE_NAME_SEPARATOR);
        if (sep <= 0 || sep == chunkId.length() - 1) {
            return chunkId;
        }
        for (int i = sep + 1; i < chunkId.length(); i++) {
            if (!Character.isDigit(chunkId.charAt(i))) {
                return chunkId;
            }
        }
        return chunkId.substring(0, sep);
    }

    /**
     * 从文件字节抽取纯文本。
     * <p>图片文件走配置的 OCR 提取器；非图片文件按扩展名经 {@link TextExtractor#auto}
     * 自动分发；均无匹配提取器时降级为 UTF-8 直读，超过 1MB 的无提取器文件跳过解码避免 OOM。</p>
     *
     * @param data   文件字节，null 时返回空字符串
     * @param fileName 文件名，null 时按非图片处理
     * @return 抽取出的纯文本，无法抽取时返回空字符串（不返回 null）
     */
    private String extractText(byte[] data, String fileName) {
        if (data == null) {
            return EMPTY;
        }
        String lower = fileName == null ? "" : fileName.toLowerCase();
        TextExtractor extractor;
        if (isImage(lower)) {
            // 图片：使用 OCR 提取器（检测器+识别器）
            extractor = setting.getTextExtractor();
        } else {
            // 非图片：按扩展名自动分发（pdf/docx/xlsx/csv/txt），无匹配时为空
            try {
                extractor = TextExtractor.auto(tempFileOf(data, fileName));
            } catch (Exception e) {
                extractor = null;
            }
        }
        if (extractor != null) {
            Path tempFile = filesDir.resolve("_temp_" + fileName);
            try {
                Files.write(tempFile, data);
                try {
                    return extractor.extractFullText(tempFile.toFile());
                } finally {
                    Files.deleteIfExists(tempFile);
                }
            } catch (Exception e) {
                log.warn("[RagPipeline] TextExtractor 抽取失败, 降级为 UTF-8 读取: {}", e.getMessage(), e);
            }
        }
        // 大文件（>1MB）无合适提取器时，跳过 UTF-8 解码以避免 OOM（二进制乱码产生海量无意义分块）
        if (exceedsExtractLimit(data)) {
            log.warn("[RagPipeline] 文件 {} 超过 1MB 且无匹配提取器, 跳过文本抽取", fileName);
            return EMPTY;
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    /**
     * 判断是否为图片文件。
     *
     * @param name 文件名（小写），不能为 null
     * @return true 表示为受支持的图片格式（jpg/jpeg/png/bmp/webp/gif）
     */
    private static boolean isImage(String name) {
        return name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")
                || name.endsWith(".bmp") || name.endsWith(".webp") || name.endsWith(".gif");
    }

    /**
     * 使用 1MB 上限判断无提取器时是否跳过 UTF-8 解码，避免二进制乱码产生海量无效分块导致 OOM。
     *
     * @param data 文件字节，不能为 null
     * @return true 表示文件超过 1MB，应跳过 UTF-8 解码
     */
    private boolean exceedsExtractLimit(byte[] data) {
        return data.length > MAX_TEXT_EXTRACT_BYTES;
    }

    /**
     * 生成临时文件路径用于扩展名识别（文件内容不实际写入，仅借用扩展名）。
     *
     * @param data     文件字节，本方法不使用，仅保留签名对称
     * @param fileName 文件名，决定扩展名
     * @return 临时文件路径（filesDir/_temp_<fileName>）
     */
    private java.io.File tempFileOf(byte[] data, String fileName) {
        return filesDir.resolve("_temp_" + fileName).toFile();
    }

    /**
     * 执行入库管线。
     *
     * @param rc RAG 上下文，须已设置 docId/fileName/fileType/data
     */
    private void runIngest(RagContext rc) {
        PipelineContext<?> ctx = new PipelineContext<>(ingestPipeline.getId(), (Object) null);
        ctx.setAttribute(RAG_CTX_KEY, rc);
        ctx.setNextNodeId(NODE_SAVE);
        ingestPipeline.resume(ctx);
    }

    /**
     * 对过滤后的来源做可选重排。
     *
     * <p>未配置重排客户端、来源不足两条或重排异常时保持原顺序（fail-open，
     * 不因重排故障让整个问答失败）；配置了 {@code rerankTopN > 0} 时只保留前 N 条。</p>
     *
     * @param rc RAG 上下文，须已设置 query/currentSources
     * @return 重排后的来源列表
     */
    private List<RagResponse.Source> rerankSources(RagContext rc) {
        List<RagResponse.Source> sources = rc.currentSources();
        RerankClient client = this.rerankClient;
        if (client == null || sources == null || sources.size() < 2) {
            return sources == null ? List.of() : sources;
        }
        try {
            List<String> documents = sources.stream().map(RagResponse.Source::content).toList();
            List<RerankResult> results = client.rerank(rc.query(), documents);
            if (results == null || results.isEmpty()) {
                return sources;
            }
            List<RagResponse.Source> reranked = new ArrayList<>(results.size());
            Set<Integer> seen = new HashSet<>(results.size());
            for (RerankResult result : results) {
                if (result.index() < 0 || result.index() >= sources.size() || !seen.add(result.index())) {
                    continue;
                }
                RagResponse.Source source = sources.get(result.index());
                double score = Double.isFinite(result.score()) ? result.score() : 0d;
                reranked.add(new RagResponse.Source(source.documentId(), source.content(),
                        score, source.isImage(), source.metadata()));
            }
            if (reranked.isEmpty()) {
                // 重排结果全部越界/重复时不能把召回结果丢掉，退回原顺序
                return sources;
            }
            int limit = rerankTopN > 0 ? Math.min(rerankTopN, reranked.size()) : reranked.size();
            return new ArrayList<>(reranked.subList(0, limit));
        } catch (Exception e) {
            log.warn("[RagPipeline] 重排失败，保留向量召回顺序: {}", e.getMessage());
            return sources;
        }
    }

    /**
     * 执行查询管线。
     *
     * @param rc RAG 上下文，须已设置 query/topK/threshold
     */
    private void runQuery(RagContext rc) {        PipelineContext<?> ctx = new PipelineContext<>(queryPipeline.getId(), (Object) null);
        ctx.setAttribute(RAG_CTX_KEY, rc);
        ctx.setNextNodeId(NODE_EMBED_QUERY);
        queryPipeline.resume(ctx);
    }

    /**
     * 获取入库管线（供外部观测或测试）。
     *
     * @return 入库 Pipeline 实例，不为 null
     */
    public Pipeline ingestPipeline() {
        return ingestPipeline;
    }

    /**
     * 获取查询管线（供外部观测或测试）。
     *
     * @return 查询 Pipeline 实例，不为 null
     */
    public Pipeline queryPipeline() {
        return queryPipeline;
    }

    @Override
    public RagClient topK(int topK) {
        this.topK = topK;
        return this;
    }

    @Override
    public RagClient similarityThreshold(double threshold) {
        this.similarityThreshold = threshold;
        return this;
    }

    /**
     * 设置可选重排客户端。
     *
     * @param rerankClient 重排客户端；null 表示关闭重排
     * @return 当前客户端
     */
    @Override
    public RagClient rerank(RerankClient rerankClient) {
        this.rerankClient = rerankClient;
        return this;
    }

    /**
     * 设置重排后保留条数。
     *
     * @param topN 保留条数；<=0 表示保留全部
     * @return 当前客户端
     */
    @Override
    public RagClient rerankTopN(int topN) {
        this.rerankTopN = topN;
        return this;
    }

    /**
     * 设置系统提示词（管线实现暂不使用，保留接口一致性）。
     *
     * @param system 系统提示词
     * @return 当前客户端
     */
    @Override
    public RagClient system(String system) {
        return this;
    }

    /**
     * 设置温度（管线实现暂不使用，保留接口一致性）。
     *
     * @param temperature 温度值
     * @return 当前客户端
     */
    @Override
    public RagClient temperature(double temperature) {
        return this;
    }

    /**
     * 设置最大输出 Token 数（管线实现暂不使用，保留接口一致性）。
     *
     * @param maxTokens 最大 Token 数
     * @return 当前客户端
     */
    @Override
    public RagClient maxTokens(int maxTokens) {
        return this;
    }

    @Override
    public RagResponse query(String query) {
        return query(query, topK, similarityThreshold);
    }

    @Override
    public RagResponse query(String query, int topK, double similarityThreshold) {
        RagContext rc = new RagContext();
        rc.query(query);
        rc.topK(topK);
        rc.threshold(similarityThreshold);
        runQuery(rc);
        return rc.currentResponse();
    }

    @Override
    public RagResponse search(String query, int topK, double similarityThreshold) {
        RagContext rc = new RagContext();
        rc.query(query);
        rc.topK(topK);
        rc.threshold(similarityThreshold);
        // 纯检索：跳过 生成 节点，只走 嵌入→检索→过滤→收集
        rc.skipGenerate(true);
        runQuery(rc);
        return rc.currentResponse();
    }

    @Override
    public void queryStream(String query, Consumer<String> consumer) {
        queryStream(query, topK, similarityThreshold, consumer);
    }

    @Override
    public void queryStream(String query, int topK, double similarityThreshold, Consumer<String> consumer) {
        RagResponse response = query(query, topK, similarityThreshold);
        consumer.accept(response.answer());
    }

    @Override
    public RagDocument uploadDocument(String fileName, byte[] data) {
        return uploadDocument(fileName, data, null);
    }

    /**
     * 上传并索引一个文档，可指定本次使用的分片器。
     *
     * <p>分割器挂在 {@link RagContext} 上而不是改 pipeline 字段：pipeline 是单例、
     * 被所有知识库共用，改字段等于改全局配置，并发上传会互相串扰。</p>
     *
     * @param fileName 文件名（带扩展名）
     * @param data     文件二进制内容
     * @param splitter 本次使用的分片器，可为 null（用全局默认）
     * @return 文档状态对象
     */
    @Override
    public RagDocument uploadDocument(String fileName, byte[] data, TextSplitter splitter) {
        String docId = UUID.randomUUID().toString().replace(UUID_DASH, EMPTY);
        return ingest(docId, fileName, data, splitter);
    }

    /**
     * 上传并索引文档，docId 由调用方指定。
     *
     * <p>{@link #uploadDocument(String, byte[], TextSplitter)} 用随机 UUID 当 docId，
     * 调用方无法从检索结果反推它对应哪个业务对象。本方法让知识库这类场景能传入
     * {@code <知识库ID>/<相对路径>} 形式的 docId，使引用可以溯源回具体文件。</p>
     *
     * <p>注意向量库（如 jvector）search 时可能不回传 metadata，此时
     * {@link #query(String, int, double)} 会按 {@code <docId>_<块号>} 的拼接规则
     * 从 chunkId 反推 docId，所以传入的 docId 里<b>不要出现下划线加纯数字的结尾</b>。</p>
     *
     * @param docId    文档 ID，不能为 null 或空白
     * @param fileName 文件名（带扩展名）
     * @param data     文件二进制内容
     * @param splitter 本次使用的分片器，可为 null（用全局默认）
     * @return 文档状态对象
     */
    @Override
    public RagDocument uploadDocumentWithId(String docId, String fileName, byte[] data, TextSplitter splitter) {
        if (StringUtils.isBlank(docId)) {
            throw new IllegalArgumentException("docId 不能为空");
        }
        return ingest(docId, fileName, data, splitter);
    }

    /**
     * 走入库管线索引一个文档（docId 已由调用方确定）。
     *
     * @param docId    文档 ID
     * @param fileName 文件名（带扩展名）
     * @param data     文件二进制内容
     * @param splitter 本次使用的分片器，可为 null（用全局默认）
     * @return 文档状态对象
     */
    private RagDocument ingest(String docId, String fileName, byte[] data, TextSplitter splitter) {
        String fileType = fileName.contains(".")
                ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase()
                : EMPTY;
        RagContext rc = new RagContext();
        rc.docId(docId);
        rc.fileName(fileName);
        rc.fileType(fileType);
        rc.data(data);
        rc.splitter(splitter);
        runIngest(rc);
        return rc.currentDocument();
    }

    @Override
    public RagDocument updateDocument(String docId, String fileName, byte[] data) {
        return updateDocument(docId, fileName, data, null);
    }

    /**
     * 更新并重建索引，可指定本次使用的分片器。
     *
     * @param docId    文档 ID
     * @param fileName 文件名
     * @param data     文件内容
     * @param splitter 本次使用的分片器，可为 null（用全局默认）
     * @return 文档状态对象
     */
    @Override
    public RagDocument updateDocument(String docId, String fileName, byte[] data, TextSplitter splitter) {
        deleteDocument(docId);
        RagContext rc = new RagContext();
        rc.docId(docId);
        rc.fileName(fileName);
        String fileType = fileName.contains(".")
                ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase()
                : EMPTY;
        rc.fileType(fileType);
        rc.data(data);
        rc.splitter(splitter);
        runIngest(rc);
        return rc.currentDocument();
    }

    @Override
    public boolean deleteDocument(String docId) {
        try {
            vectorStorage.removeByIdPrefix(docId + FILE_NAME_SEPARATOR);
        } catch (Exception e) {
            log.warn("[RagPipeline] 清理向量失败: {}", e.getMessage(), e);
        }
        try {
            uploadProvider.delete(docId);
        } catch (Exception e) {
            log.warn("[RagPipeline] 删除上传文件失败: {}", e.getMessage(), e);
        }
        // 清理分块内容缓存
        chunkContentCache.keySet().removeIf(k -> k.startsWith(docId + FILE_NAME_SEPARATOR));
        persistChunkContentCache();
        boolean removed = documents.removeIf(d -> d.id().equals(docId));
        if (removed) {
            persistDocuments();
        }
        return removed;
    }

    @Override
    public List<RagDocument> listDocuments(int page, int pageSize) {
        if (page < 1) {
            // 契约是 1 基页码；越界页码按第 1 页处理，避免 (page-1)*pageSize 为负导致 subList 抛异常
            page = 1;
        }
        List<RagDocument> sorted = documents.stream()
                .sorted((a, b) -> Long.compare(b.createTime(), a.createTime()))
                .collect(Collectors.toList());
        int from = (page - 1) * pageSize;
        if (from >= sorted.size()) {
            return List.of();
        }
        return sorted.subList(from, Math.min(from + pageSize, sorted.size()));
    }

    @Override
    public int documentCount() {
        return documents.size();
    }

    /**
     * 重新索引所有 READY 状态的文档。
     * <p>先快照再清空文档列表，逐个重新走入库管线，避免迭代期间追加导致
     * ConcurrentModificationException；单个文档失败仅记录日志不中断整体。</p>
     *
     * @return 成功重新索引的文档数量
     *
     * 快照迭代前的文档列表，避免入库管线的 collect 节点向 documents 追加导致
     * ConcurrentModificationException。
     * @return 文档快照列表（新建 ArrayList，不含原引用），不为 null
     */
    private List<RagDocument> snapshotDocuments() {
        return Wraps.list(documents);
    }

    @Override
    public int reindex() {
        List<RagDocument> snapshot = snapshotDocuments();
        vectorStorage.clear();
        chunkContentCache.clear();
        documents.clear();
        int count = 0;
        for (RagDocument doc : snapshot) {
            if (!STATUS_READY.equals(doc.status())) {
                continue;
            }
            try {
                RagContext rc = new RagContext();
                rc.docId(doc.id());
                rc.fileName(doc.fileName());
                rc.fileType(doc.fileType());
                byte[] fileData = uploadProvider.read(doc.id());
                rc.data(fileData);
                runIngest(rc);
                count++;
            } catch (Exception e) {
                log.warn("[RagPipeline] 重新索引失败: {}", e.getMessage(), e);
            }
        }
        persistDocuments();
        return count;
    }

    @Override
    public String readDocumentContent(String docId) {
        Optional<RagDocument> opt = documents.stream().filter(d -> d.id().equals(docId)).findFirst();
        if (opt.isEmpty()) {
            return EMPTY;
        }
        try {
            byte[] data = uploadProvider.read(docId);
            return data != null ? new String(data, StandardCharsets.UTF_8) : EMPTY;
        } catch (Exception e) {
            log.warn("[RagPipeline] 读取文档内容失败: docId={}, error={}", docId, e.getMessage(), e);
            return EMPTY;
        }
    }

    @Override
    public byte[] readDocumentBytes(String docId) {
        // 文档不在内存列表（未入库或已删除）时返回空数组
        Optional<RagDocument> opt = documents.stream().filter(d -> d.id().equals(docId)).findFirst();
        if (opt.isEmpty()) {
            return new byte[0];
        }
        try {
            byte[] data = uploadProvider.read(docId);
            return data != null ? data : new byte[0];
        } catch (Exception e) {
            log.warn("[RagPipeline] 读取文档字节失败: docId={}, error={}", docId, e.getMessage(), e);
            return new byte[0];
        }
    }

    @Override
    public RagClientSetting getSetting() {
        return setting;
    }

    @Override
    public void setChatClient(ChatClient chatClient) {
        setting.setChatClient(chatClient);
    }

    @Override
    public void setEmbeddingClient(EmbeddingClient embeddingClient) {
        setting.setEmbeddingClient(embeddingClient);
    }

    /**
     * 分块内容缓存落盘路径。
     *
     * @return uploadDir 下的缓存文件路径
     */
    private Path chunkContentCachePath() {
        return uploadDir.resolve(CHUNK_CONTENT_CACHE_FILE);
    }

    /**
     * 从磁盘加载分块内容缓存（进程重启后恢复检索引用的原文）。
     */
    private void loadChunkContentCache() {
        Path path = chunkContentCachePath();
        if (!Files.exists(path)) {
            return;
        }
        try {
            int loaded = 0;
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (line.isEmpty()) {
                    continue;
                }
                int tab = line.indexOf('\t');
                if (tab <= 0) {
                    continue;
                }
                String chunkId = line.substring(0, tab);
                String content = new String(Base64.getDecoder().decode(line.substring(tab + 1)),
                        StandardCharsets.UTF_8);
                chunkContentCache.put(chunkId, content);
                loaded++;
            }
            log.info("[RagPipeline] 载入分块内容缓存 {} 条", loaded);
        } catch (Exception e) {
            log.warn("[RagPipeline] 载入分块内容缓存失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 把分块内容缓存落盘。每行 {@code chunkId<TAB>base64(content)}，
     * 用 Base64 规避内容里的换行 / 制表符。
     */
    private void persistChunkContentCache() {
        Path path = chunkContentCachePath();
        try {
            Files.createDirectories(path.getParent());
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> entry : chunkContentCache.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) {
                    continue;
                }
                sb.append(entry.getKey()).append('\t')
                        .append(Base64.getEncoder().encodeToString(
                                entry.getValue().getBytes(StandardCharsets.UTF_8)))
                        .append('\n');
            }
            Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("[RagPipeline] 分块内容缓存落盘失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 从磁盘恢复文档登记表，并与分块内容缓存交叉校验。
     *
     * <p>登记表原先是纯内存的 {@code CopyOnWriteArrayList}：进程重启后
     * {@link #listDocuments} 返回空表，而向量与上传文件都还在磁盘上，知识库页面只能把
     * 已索引的文件全部显示成「待重建索引」。这里把登记表落到 {@code uploadDir/documents.json}，
     * 启动时读回。</p>
     *
     * <p>恢复不是无条件照抄历史状态：</p>
     * <ul>
     *     <li>{@code PROCESSING} 表示进程在入库途中断掉，改判 {@code FAILED} 并写明原因，
     *     避免永远停在「解析中」；</li>
     *     <li>{@code READY} 但分块内容缓存里没有任何对应分块，说明引用原文已不可回读，
     *     同样改判 {@code FAILED} 并提示重建索引——宁可报「索引缺失」，也不能谎报「已完成」；</li>
     *     <li>登记表不存在（老版本升级上来的库）但分块缓存有记录时，按缓存反推文档，
     *     有分块即视为已索引，避免存量库重启后集体变「待重建」。</li>
     * </ul>
     */
    private void loadDocuments() {
        Map<String, Integer> chunkCounts = countCachedChunks();
        List<RagDocument> stored = readDocumentsDb();
        Map<String, RagDocument> merged = new LinkedHashMap<>();
        for (RagDocument doc : stored) {
            if (doc == null || StringUtils.isBlank(doc.id())) {
                continue;
            }
            RagDocument fixed = normalizeRestored(doc, chunkCounts);
            merged.merge(fixed.id(), fixed,
                    (older, newer) -> older.createTime() >= newer.createTime() ? older : newer);
        }
        for (Map.Entry<String, Integer> entry : chunkCounts.entrySet()) {
            if (merged.containsKey(entry.getKey())) {
                continue;
            }
            merged.put(entry.getKey(), documentFromDocId(entry.getKey(), entry.getValue()));
        }
        documents.addAll(merged.values());
        if (!merged.isEmpty()) {
            log.info("[RagPipeline] 恢复文档登记表 {} 篇（落盘 {} 篇，分块缓存 {} 篇）",
                    merged.size(), stored.size(), chunkCounts.size());
        }
    }

    /**
     * 校正恢复出来的文档状态，避免把「已不可回读」谎报成「已完成」。
     *
     * @param doc         登记表里的文档记录
     * @param chunkCounts 文档 ID → 已缓存分块数
     * @return 校正后的文档记录
     */
    private static RagDocument normalizeRestored(RagDocument doc, Map<String, Integer> chunkCounts) {
        int chunks = chunkCounts.getOrDefault(doc.id(), 0);
        if (STATUS_PROCESSING.equals(doc.status())) {
            return doc.withError("进程重启导致索引中断，请重建索引");
        }
        if (STATUS_READY.equals(doc.status()) && chunks == 0) {
            return doc.withError("分块内容缓存缺失，引用原文不可回读，请重建索引");
        }
        return doc;
    }

    /**
     * 按文档 ID 合成一条已索引记录（用于登记表缺失、只有分块缓存的存量数据）。
     *
     * @param docId      文档 ID（{@code <知识库ID>/<相对路径>}）
     * @param chunkCount 已缓存分块数
     * @return 合成的文档记录，状态为 READY
     */
    private RagDocument documentFromDocId(String docId, int chunkCount) {
        int slash = docId.lastIndexOf('/');
        String fileName = slash >= 0 ? docId.substring(slash + 1) : docId;
        String fileType = fileName.contains(".")
                ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase()
                : EMPTY;
        long fileSize = 0L;
        try {
            byte[] data = uploadProvider.read(docId);
            fileSize = data == null ? 0L : data.length;
        } catch (Exception e) {
            log.debug("[RagPipeline] 恢复文档时读取原文件失败: {} - {}", docId, e.getMessage());
        }
        return new RagDocument(docId, fileName, fileType, fileSize, chunkCount, STATUS_READY, null,
                System.currentTimeMillis(), Map.of());
    }

    /**
     * 统计分块缓存里每篇文档的分块数。
     *
     * <p>分块缓存是唯一持久化的「分块是否真的入了向量库」证据：每个成功写向量的分块
     * 都会在缓存里留一行（见 {@code NODE_EMBED} 的落盘逻辑），删除文档时同步清理。
     * 因此可用它校验登记表里的 READY 是否仍然站得住。</p>
     *
     * @return 文档 ID → 分块数
     */
    private Map<String, Integer> countCachedChunks() {
        var counts = new HashMap<String, Integer>();
        for (String chunkId : chunkContentCache.keySet()) {
            String docId = docIdFromChunkId(chunkId);
            if (docId == null) {
                continue;
            }
            counts.merge(docId, 1, Integer::sum);
        }
        return counts;
    }

    /**
     * 从分块 ID 反推文档 ID（分块 ID 规则：{@code <docId>_<块号>}）。
     *
     * <p>文档 ID 本身可能含下划线（相对路径里的文件名），所以只能从最后一段判断：
     * 末段必须全是数字才认作块号，否则不是分块 ID。</p>
     *
     * @param chunkId 分块 ID
     * @return 文档 ID，无法反推时为 null
     */
    private static String docIdFromChunkId(String chunkId) {
        if (chunkId == null) {
            return null;
        }
        int sep = chunkId.lastIndexOf(FILE_NAME_SEPARATOR);
        if (sep <= 0 || sep == chunkId.length() - 1) {
            return null;
        }
        for (int i = sep + 1; i < chunkId.length(); i++) {
            if (!Character.isDigit(chunkId.charAt(i))) {
                return null;
            }
        }
        return chunkId.substring(0, sep);
    }

    /**
     * 读取文档登记表。
     *
     * @return 文档列表；文件不存在或解析失败时返回空列表（按「无历史记录」处理）
     */
    private List<RagDocument> readDocumentsDb() {
        if (!Files.exists(documentsDbPath)) {
            return List.of();
        }
        try {
            List<RagDocument> docs = DOCUMENTS_MAPPER.readValue(documentsDbPath.toFile(), DOCUMENT_LIST_TYPE);
            return docs == null ? List.of() : docs;
        } catch (Exception e) {
            log.warn("[RagPipeline] 读取文档登记表失败，按空表处理: {}", e.getMessage(), e);
            return List.of();
        }
    }

    /**
     * 把文档登记表落盘。
     *
     * <p>先写临时文件再原子替换：进程被强杀时不会留下半截 JSON，下次启动仍能读到
     * 上一个完整版本，而不是整表丢失。</p>
     */
    private synchronized void persistDocuments() {
        try {
            Files.createDirectories(documentsDbPath.getParent());
            Path tmp = documentsDbPath.resolveSibling(DOCUMENTS_DB_FILE + ".tmp");
            DOCUMENTS_MAPPER.writeValue(tmp.toFile(), new ArrayList<>(documents));
            try {
                Files.move(tmp, documentsDbPath,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                // 部分文件系统不支持原子移动，退化为普通替换
                Files.move(tmp, documentsDbPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("[RagPipeline] 文档登记表落盘失败: {}", e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        // 关闭前落盘并关闭向量存储：不 close 时部分实现（jvector ON_DISK）不会 flush 索引。
        persistDocuments();
        persistChunkContentCache();
        try {
            if (vectorStorage != null) {
                vectorStorage.close();
            }
        } catch (Exception e) {
            log.warn("[RagPipeline] 关闭向量存储失败: {}", e.getMessage(), e);
        }
        log.info("[RagPipeline] 已关闭");
    }

    /**
     * RAG 管道构建器，链式配置各组件后 {@link #build()} 生成 {@link RagPipeline}。
     *
     * <p>未显式设置的字段采用默认值：uploadDir 为 {@code ./rag-uploads}，
     * topK 为 5，similarityThreshold 为 0.7。</p>
     *
     * @author CH
     * @since 4.0.0.42
     */
    public static class Builder {
        /**
         * 对话生成模型客户端
         */
        private ChatClient chatClient;
        /**
         * 嵌入向量模型客户端
         */
        private EmbeddingClient embeddingClient;
        /**
         * 图片 OCR 文本提取器（可选，非图片文件不使用）
         */
        private TextExtractor textExtractor;
        /**
         * 文本分块器
         */
        private TextSplitter textSplitter;
        /**
         * 向量存储
         */
        private VectorStorage vectorStorage;
        /**
         * 上传文件根目录，默认 ./rag-uploads
         */
        private String uploadDir = "./rag-uploads";
        /**
         * 查询 TopK，默认 5
         */
        private int topK = 5;
        /**
         * 查询相似度阈值，默认 0.7
         */
        private double similarityThreshold = 0.7;
        /**
         * 系统提示词（可选）
         */
        private String systemPrompt;

        /**
         * 设置对话生成模型客户端。
         *
         * @param chatClient 客户端实例
         * @return 当前构建器
         */
        public Builder chatClient(ChatClient chatClient) {
            this.chatClient = chatClient;
            return this;
        }

        /**
         * 设置嵌入向量模型客户端。
         *
         * @param embeddingClient 客户端实例
         * @return 当前构建器
         */
        public Builder embeddingClient(EmbeddingClient embeddingClient) {
            this.embeddingClient = embeddingClient;
            return this;
        }

        /**
         * 设置图片 OCR 文本提取器（仅图片文件使用）。
         *
         * @param textExtractor 提取器实例，可为 null（非图片场景）
         * @return 当前构建器
         */
        public Builder textExtractor(TextExtractor textExtractor) {
            this.textExtractor = textExtractor;
            return this;
        }

        /**
         * 设置文本分块器。
         *
         * @param textSplitter 分块器实例
         * @return 当前构建器
         */
        public Builder textSplitter(TextSplitter textSplitter) {
            this.textSplitter = textSplitter;
            return this;
        }

        /**
         * 设置向量存储。
         *
         * @param vectorStorage 存储实例
         * @return 当前构建器
         */
        public Builder vectorStorage(VectorStorage vectorStorage) {
            this.vectorStorage = vectorStorage;
            return this;
        }

        /**
         * 设置上传文件根目录。
         *
         * @param uploadDir 目录路径
         * @return 当前构建器
         */
        public Builder uploadDir(String uploadDir) {
            this.uploadDir = uploadDir;
            return this;
        }

        /**
         * 设置查询 TopK。
         *
         * @param topK 返回的最大来源数量，最小 1
         * @return 当前构建器
         */
        public Builder topK(int topK) {
            this.topK = topK;
            return this;
        }

        /**
         * 设置查询相似度阈值。
         *
         * @param similarityThreshold 阈值 0~1，低于该值的检索结果被过滤
         * @return 当前构建器
         */
        public Builder similarityThreshold(double similarityThreshold) {
            this.similarityThreshold = similarityThreshold;
            return this;
        }

        /**
         * 设置系统提示词（可选）。
         *
         * @param systemPrompt 系统提示词，null 表示不附加
         * @return 当前构建器
         */
        public Builder systemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
            return this;
        }

        /**
         * 构建 RAG 管道实例。
         *
         * @return 配置完成的 {@link RagPipeline} 实例，不为 null
         */
        public RagPipeline build() {
            RagClientSetting setting = RagClientSetting.builder()
                    .chatClient(chatClient)
                    .embeddingClient(embeddingClient)
                    .textExtractor(textExtractor)
                    .textSplitter(textSplitter)
                    .vectorStorage(vectorStorage)
                    .uploadDir(uploadDir)
                    .topK(topK)
                    .similarityThreshold(similarityThreshold)
                    .systemPrompt(systemPrompt)
                    .build();
            return new RagPipeline(setting);
        }
    }

    /**
     * RAG 管线内部上下文：贯穿入库/查询各节点的临时数据载体。
     * <p>字段均为「当前节点写入、后续节点读取」的流水线状态，方法名即字段名（JavaBean 风格）。</p>
     *
     * @author CH
     * @since 4.0.0.42
     */
    private static class RagContext {
        /**
         * 文档 ID（入库节点写入）
         */
        private String docId;
        /**
         * 文件名
         */
        private String fileName;
        /**
         * 文件类型（扩展名）
         */
        private String fileType;
        /**
         * 文件原始字节
         */
        private byte[] data;
        /**
         * 本次入库专用的分片器；为 null 时用 pipeline 的全局 {@code textSplitter}。
         *
         * <p>放在上下文里而不是改成 pipeline 字段：pipeline 是<b>单例且被所有知识库共用</b>，
         * 改它的字段等于改全局配置，并发上传时会互相串扰。</p>
         */
        private TextSplitter splitter;
        /**
         * 查询语句
         */
        private String query;
        /**
         * 查询 TopK
         */
        private int topK;
        /**
         * 查询相似度阈值
         */
        private double threshold;

        /**
         * 当前保存后的文件 ID
         */
        private String currentFileId;
        /**
         * 当前抽取出的纯文本
         */
        private String currentText;
        /**
         * 当前分块列表
         */
        private List<TextChunk> currentChunks;
        /**
         * 当前入库的分块数量
         */
        private int currentChunkCount;
        /**
         * 当前节点记录的错误信息（null 表示无错误）
         */
        private String currentError;
        /**
         * 当前查询语句的向量
         */
        private float[] currentQueryVector;
        /**
         * 当前检索命中的向量列表
         */
        private List<Vector> currentResults;
        /**
         * 当前过滤后的来源列表
         */
        private List<RagResponse.Source> currentSources;
        /**
         * 当前模型生成的回答
         */
        private String currentAnswer;
        /**
         * 当前组装的查询响应
         */
        private RagResponse currentResponse;
        /**
         * 是否跳过 生成 节点（纯检索场景：只做 嵌入→检索→过滤→收集，不调用 LLM）
         */
        private boolean skipGenerate;
        /**
         * 是否处理中（预留）
         */
        private boolean processing;
        /**
         * 当前入库的文档元数据
         */
        private RagDocument currentDocument;

        /**
         * 获取文档 ID
         * @return 返回值
        */
        public String docId() {
            return docId;
        }
        /**
         * 设置文档 ID
         * @param docId 字符串
         * @return 返回值
        */
        public void docId(String docId) {
            this.docId = docId;
        }
        /**
         * 获取文件名
         * @return 返回值
        */
        public String fileName() {
            return fileName;
        }
        /**
         * 设置文件名
         * @param fileName 字符串
         * @return 返回值
        */
        public void fileName(String fileName) {
            this.fileName = fileName;
        }
        /**
         * 获取文件类型
         * @return 返回值
        */
        public String fileType() {
            return fileType;
        }
        /**
         * 设置文件类型
         * @param fileType 字符串
         * @return 返回值
        */
        public void fileType(String fileType) {
            this.fileType = fileType;
        }
        /**
         * 获取文件字节
         * @return 返回值
        */
        public byte[] data() {
            return data;
        }
        /**
         * 设置文件字节
         * @param data 参数
         * @return 返回值
        */
        public void data(byte[] data) {
            this.data = data;
        }
        /**
         * 获取本次入库专用的分片器
         *
         * @return 分片器，null 表示用全局默认
         */
        public TextSplitter splitter() {
            return splitter;
        }
        /**
         * 设置本次入库专用的分片器
         *
         * @param splitter 分片器，null 表示用全局默认
         */
        public void splitter(TextSplitter splitter) {
            this.splitter = splitter;
        }
        /**
         * 获取查询语句
         * @return 返回值
        */
        public String query() {
            return query;
        }
        /**
         * 设置查询语句
         * @param query 查询
         * @return 返回值
        */
        public void query(String query) {
            this.query = query;
        }
        /**
         * 获取 TopK
         * @return 返回值
        */
        public int topK() {
            return topK;
        }
        /**
         * 设置 TopK
         * @param topK 整数
         * @return 返回值
        */
        public void topK(int topK) {
            this.topK = topK;
        }
        /**
         * 获取相似度阈值
         * @return 返回值
        */
        public double threshold() {
            return threshold;
        }
        /**
         * 设置相似度阈值
         * @param threshold 双精度数
         * @return 返回值
        */
        public void threshold(double threshold) {
            this.threshold = threshold;
        }
        /**
         * 获取文件 ID
         * @return 返回值
        */
        public String currentFileId() {
            return currentFileId;
        }
        /**
         * 设置文件 ID
         * @param currentFileId 字符串
         * @return 返回值
        */
        public void currentFileId(String currentFileId) {
            this.currentFileId = currentFileId;
        }
        /**
         * 获取抽取文本
         * @return 返回值
        */
        public String currentText() {
            return currentText;
        }
        /**
         * 设置抽取文本
         * @param currentText 字符串
         * @return 返回值
        */
        public void currentText(String currentText) {
            this.currentText = currentText;
        }
        /**
         * 获取分块列表
         * @return 返回值
        */
        public List<TextChunk> currentChunks() {
            return currentChunks;
        }
        /**
         * 设置分块列表
         * @param currentChunks 参数
         * @return 返回值
        */
        public void currentChunks(List<TextChunk> currentChunks) {
            this.currentChunks = currentChunks;
        }
        /**
         * 获取入库分块数
         * @return 返回值
        */
        public int currentChunkCount() {
            return currentChunkCount;
        }
        /**
         * 设置入库分块数
         * @param currentChunkCount 整数
         * @return 返回值
        */
        public void currentChunkCount(int currentChunkCount) {
            this.currentChunkCount = currentChunkCount;
        }
        /**
         * 获取错误信息
         * @return 返回值
        */
        public String currentError() {
            return currentError;
        }
        /**
         * 设置错误信息
         * @param currentError 字符串
         * @return 返回值
        */
        public void currentError(String currentError) {
            this.currentError = currentError;
        }
        /**
         * 获取查询向量
         * @return 返回值
        */
        public float[] currentQueryVector() {
            return currentQueryVector;
        }
        /**
         * 设置查询向量
         * @param currentQueryVector 参数
         * @return 返回值
        */
        public void currentQueryVector(float[] currentQueryVector) {
            this.currentQueryVector = currentQueryVector;
        }
        /**
         * 获取检索命中向量
         * @return 返回值
        */
        public List<Vector> currentResults() {
            return currentResults;
        }
        /**
         * 设置检索命中向量
         * @param currentResults 参数
         * @return 返回值
        */
        public void currentResults(List<Vector> currentResults) {
            this.currentResults = currentResults;
        }
        /**
         * 获取过滤后来源
         * @return 返回值
        */
        public List<RagResponse.Source> currentSources() {
            return currentSources;
        }
        /**
         * 设置过滤后来源
         * @param currentSources 参数
         * @return 返回值
        */
        public void currentSources(List<RagResponse.Source> currentSources) {
            this.currentSources = currentSources;
        }
        /**
         * 获取模型回答
         * @return 返回值
        */
        public String currentAnswer() {
            return currentAnswer;
        }
        /**
         * 设置模型回答
         * @param currentAnswer 字符串
         * @return 返回值
        */
        public void currentAnswer(String currentAnswer) {
            this.currentAnswer = currentAnswer;
        }
        /**
         * 获取查询响应
         * @return 返回值
        */
        public RagResponse currentResponse() {
            return currentResponse;
        }
        /**
         * 设置查询响应
         * @param currentResponse 参数
         * @return 返回值
        */
        public void currentResponse(RagResponse currentResponse) {
            this.currentResponse = currentResponse;
        }
        /**
         * 获取跳过生成标志
         *
         * @return 为 true 时只检索不调用 LLM
         */
        public boolean skipGenerate() {
            return skipGenerate;
        }
        /**
         * 设置跳过生成标志
         *
         * @param skipGenerate 为 true 时只检索不调用 LLM
         */
        public void skipGenerate(boolean skipGenerate) {
            this.skipGenerate = skipGenerate;
        }
        /**
         * 获取处理中标志
         * @return 返回值
        */
        public boolean processing() {
            return processing;
        }
        /**
         * 设置处理中标志
         * @param processing 布尔值
         * @return 返回值
        */
        public void processing(boolean processing) {
            this.processing = processing;
        }
        /**
         * 获取入库文档元数据
         * @return 返回值
        */
        public RagDocument currentDocument() {
            return currentDocument;
        }
        /**
         * 设置入库文档元数据
         * @param currentDocument 参数
         * @return 返回值
        */
        public void currentDocument(RagDocument currentDocument) {
            this.currentDocument = currentDocument;
        }
    }

    /**
     * 向量分块元数据：随分块向量一同存入向量库的固定 5 键结构。
     *
     * <p>用 record 承载（规约八：固定结构数据禁用 Map）；写库时展开为
     * {@code Map<String,Object>} 以匹配 {@link VectorStorage} 的通用元数据签名。</p>
     *
     * @param content    分块原文
     * @param docId      文档 ID
     * @param fileName   文件名
     * @param fileType   文件类型（扩展名）
     * @param chunkIndex 分块序号
     * @author CH
     * @since 4.0.0.42
     */
    private record VectorChunkMeta(
            String content,
            String docId,
            String fileName,
            String fileType,
            int chunkIndex
    ) {
    }
}