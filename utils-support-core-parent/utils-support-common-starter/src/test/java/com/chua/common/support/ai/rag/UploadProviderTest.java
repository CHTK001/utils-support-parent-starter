package com.chua.common.support.ai.rag;

import com.chua.common.support.ai.rag.RagClient.UploadProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RagClient.UploadProvider} 门户测试：本地文件落盘实现真实往返。
 *
 * <p>门户入口 = {@code ServiceProvider.of(UploadProvider.class).getNewExtension("local", uploadDir)}
 * （实现需上传根目录入参）；断言落在「注册表、upload 落盘 files/{docId} 并回读一致、
 * 不存在读回 null、删除真删文件、嵌套 docId 建父目录、路径穿越/反斜杠/空白拒绝」上。
 * 读路径先查内存缓存、miss 后从文件重载并回填缓存，断言以文件存在性与字节相等为准。</p>
 */
class UploadProviderTest {

    private static UploadProvider provider(Path dir) {
        UploadProvider provider = ServiceProvider.of(UploadProvider.class)
                .getNewExtension("local", dir.toString());
        assertNotNull(provider, "local 上传实现必须可经 SPI 创建");
        return provider;
    }

    @Test
    void localProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(UploadProvider.class).getExtensions();
        assertTrue(names.contains("LOCAL"), "注册表必须含 LOCAL，实际 " + names);
        assertNull(ServiceProvider.of(UploadProvider.class).getExtension("no-such-upload"),
                "未知实现必须返回 null");
    }

    @Test
    void uploadReadDeleteRoundTrip(@TempDir Path dir) throws Exception {
        UploadProvider provider = provider(dir);
        String id = provider.upload("doc1", "a.txt", "hello".getBytes(StandardCharsets.UTF_8));
        assertEquals("doc1", id, "upload 返回的 fileId 必须等于 docId");
        assertTrue(Files.exists(dir.resolve("files").resolve("doc1")), "文件必须落盘到 files/{docId}");
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), provider.read("doc1"));
        assertNull(provider.read("never-uploaded"), "未上传的 id 读回必须为 null");

        assertTrue(provider.delete("doc1"), "删除已存在文件必须返回 true");
        assertFalse(Files.exists(dir.resolve("files").resolve("doc1")));
        assertNull(provider.read("doc1"), "删除后读回必须为 null（缓存已清且文件已删）");
        assertFalse(provider.delete("doc1"), "重复删除必须返回 false");
    }

    @Test
    void nestedDocIdCreatesParentDirectories(@TempDir Path dir) throws Exception {
        UploadProvider provider = provider(dir);
        String id = provider.upload("lib1/sub/doc.txt", "doc.txt", "nested".getBytes(StandardCharsets.UTF_8));
        assertEquals("lib1/sub/doc.txt", id);
        assertTrue(Files.exists(dir.resolve("files").resolve("lib1").resolve("sub").resolve("doc.txt")),
                "含斜杠的 docId 必须建多级父目录并落盘");
        assertArrayEquals("nested".getBytes(StandardCharsets.UTF_8), provider.read("lib1/sub/doc.txt"));
        assertTrue(provider.delete("lib1/sub/doc.txt"));
    }

    @Test
    void traversalAndBlankIdsAreRejected(@TempDir Path dir) {
        UploadProvider provider = provider(dir);
        assertThrows(IllegalArgumentException.class,
                () -> provider.upload("../evil", "e.txt", "x".getBytes(StandardCharsets.UTF_8)),
                "../ 穿越必须拒绝");
        assertThrows(IllegalArgumentException.class,
                () -> provider.upload("..\\evil2", "e.txt", "x".getBytes(StandardCharsets.UTF_8)),
                "反斜杠穿越必须同样拒绝（Windows/跨平台口径）");
        assertThrows(IllegalArgumentException.class,
                () -> provider.upload(" ", "e.txt", "x".getBytes(StandardCharsets.UTF_8)),
                "空白 docId 必须拒绝");
        assertFalse(Files.exists(dir.resolve("evil")), "被拒绝的上传不得落盘");
    }
}
