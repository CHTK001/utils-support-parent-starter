package com.chua.common.support.ai.rag;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.embedding.EmbeddingClient;
import com.chua.common.support.ai.splitter.SentenceTextSplitter;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.vector.VectorCompareAlgorithm;
import com.chua.common.support.vector.VectorStorage;
import com.chua.common.support.vector.VectorStorageProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RagClient} 门户测试：本地 {@code memory} 实现全链真实自证。
 *
 * <p>门户入口 = {@link RagClient#create(String, RagClientSetting)}（SPI 按名取实现）；
 * 组装 = 本地真实组件：{@link MemoryEmbeddingClient}（哈希伪向量）+
 * {@link SentenceTextSplitter} + {@code MemoryVectorStorage}（余弦）+
 * memory ChatClient（回显 prompt）。上传 → 分块 → 向量化 → 检索 → 回答/纯检索
 * 全程真实执行，无 mock；断言落在「文档状态、召回来源、回答含上下文、删除生效」上。
 * {@code search()} 是纯检索（不调 LLM），其实现是默认方法丢弃回答后返回，
 * 本类据此断言 answer=null 而 sources 非空。</p>
 */
class RagClientTest {

    private static RagClientSetting setting(Path uploadDir) {
        VectorStorage storage = VectorStorageProvider.create("memory", 1536, VectorCompareAlgorithm.cosine(), null);
        assertNotNull(storage, "memory 向量存储必须可创建");
        return RagClientSetting.builder()
                .chatClient(ChatClient.create("memory", null))
                .embeddingClient(EmbeddingClient.create("memory", null))
                .textSplitter(new SentenceTextSplitter())
                .vectorStorage(storage)
                .uploadDir(uploadDir.toString())
                .build();
    }

    private static RagClient client(Path uploadDir) {
        RagClient client = RagClient.create("memory", setting(uploadDir));
        assertNotNull(client, "memory RagClient 必须可经 SPI 创建");
        return client;
    }

    @Test
    void memoryProviderRegisteredAndUnknownNull(@TempDir Path dir) {
        Set<String> names = ServiceProvider.of(RagClient.class).getExtensions();
        assertTrue(names.contains("MEMORY"), "SPI 注册表必须包含 MEMORY，实际 " + names);
        assertNotNull(RagClient.create("memory", setting(dir)));
        assertNull(RagClient.create("no-such-rag-provider", setting(dir)),
                "未知 provider 必须返回 null");
    }

    @Test
    void uploadIndexesDocumentAndQueryRecallsIt(@TempDir Path dir) throws Exception {
        RagClient client = client(dir);
        String text = "退款政策说明。用户可在七日内申请退款。退款将在三个工作日内到账。联系客服获取帮助。";
        RagDocument doc = client.uploadDocument("policy.txt", text.getBytes(StandardCharsets.UTF_8));
        assertEquals("READY", doc.status(), "上传后文档必须就绪，实际 " + doc.status() + " err=" + doc.errorMessage());
        assertEquals(1, doc.chunkCount(), "短文本应为 1 个分块");
        assertNull(doc.errorMessage());
        assertEquals(1, client.documentCount());
        assertEquals(1, client.listDocuments(1, 10).size());
        assertEquals(doc.id(), client.listDocuments(1, 10).get(0).id());

        // 原文件已落盘：LocalFileUploadProvider 以 docId 为文件 id 存到 files/{docId}
        // （探针实证；注意 reindex() 按 {docId}_{fileName} 找文件，与此落盘形态不一致——已知观察项，本批只断言真实落盘）
        assertTrue(Files.exists(dir.resolve("files").resolve(doc.id())),
                "原文件必须落盘到 files/{docId}");

        RagResponse response = client.query("退款政策说明。用户可在七日内申请退款");
        assertEquals(1, response.sources().size(), "同文本查询必须召回该文档分块");
        assertEquals(doc.id(), response.sources().get(0).documentId());
        assertTrue(response.sources().get(0).content().contains("退款"),
                "来源片段必须含原文，实际 " + response.sources().get(0).content());
        assertNotNull(response.answer());
        assertTrue(response.answer().contains("退款政策说明"),
                "回答（回显 prompt）必须带入检索上下文，实际 " + response.answer());
    }

    @Test
    void pureSearchDoesNotCallLlmButRecalls(@TempDir Path dir) throws Exception {
        RagClient client = client(dir);
        RagDocument doc = client.uploadDocument("note.txt",
                "会议结论。项目下周上线。需要准备回滚方案。".getBytes(StandardCharsets.UTF_8));
        assertEquals("READY", doc.status());

        RagResponse search = client.search("会议结论。项目下周上线", 5, 0.1);
        assertNull(search.answer(), "纯检索的 answer 必须为 null（不调 LLM）");
        assertEquals(1, search.sources().size(), "纯检索必须召回命中片段");
        assertEquals(doc.id(), search.sources().get(0).documentId());
    }

    @Test
    void queryStreamDeliversAnswerAndDeleteRemoves(@TempDir Path dir) throws Exception {
        RagClient client = client(dir);
        RagDocument doc = client.uploadDocument("stream.txt",
                "流式查询测试。第一句话。第二句话。".getBytes(StandardCharsets.UTF_8));
        assertEquals("READY", doc.status());

        AtomicReference<String> streamed = new AtomicReference<>();
        client.queryStream("流式查询测试。第一句话", streamed::set);
        assertNotNull(streamed.get(), "流式查询必须回调答案");
        assertTrue(streamed.get().contains("流式查询测试"), "流式答案必须含检索上下文");

        assertEquals("流式查询测试。第一句话。第二句话。",
                client.readDocumentContent(doc.id()), "回读原文必须与上传一致");
        assertTrue(client.deleteDocument(doc.id()), "删除必须返回 true");
        assertEquals(0, client.documentCount(), "删除后计数必须归零");
        assertTrue(client.query("流式查询测试。第一句话").sources().isEmpty(),
                "删除后检索不得再召回");
        assertFalse(client.deleteDocument(doc.id()), "重复删除必须返回 false");
    }

    @Test
    void blankDocIdRejectedAndEmptyDocumentFails(@TempDir Path dir) throws Exception {
        RagClient client = client(dir);
        assertThrows(IllegalArgumentException.class,
                () -> client.uploadDocumentWithId("  ", "a.txt", "x".getBytes(StandardCharsets.UTF_8), null),
                "空白 docId 必须拒绝");
        RagDocument empty = client.uploadDocument("empty.txt", new byte[0]);
        assertEquals("FAILED", empty.status(), "空文件抽取为空必须 FAILED 而不是 READY，实际 " + empty.status());
        assertNotNull(empty.errorMessage());
    }
}
