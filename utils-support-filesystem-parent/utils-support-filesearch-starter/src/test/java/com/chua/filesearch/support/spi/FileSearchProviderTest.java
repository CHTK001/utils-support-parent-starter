package com.chua.filesearch.support.spi;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.filesearch.support.spi.impl.NativeFileSearchProvider;
import com.chua.filesystem.support.filesearch.model.FileInfo;
import com.chua.filesystem.support.filesearch.model.FileSearchCriteria;
import com.chua.filesystem.support.filesearch.spi.FileSearchProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileSearchProvider} 门户测试：native 实现的真实目录搜索。
 *
 * <p>门户入口 = SPI 按名取 {@code native} 实现后 {@code searchFiles(criteria)}。
 * Rust 原生库未装配时实现自动回退 JDK 遍历（探针实证：三路真实返回），
 * 本测试以回退链路的业务结论为准断言：注册表、按目录递归列出全部文件、
 * 文件名模式过滤、缺失根路径返回空列表。原生加速路径本身标未实测。</p>
 */
class FileSearchProviderTest {

    private static Path sampleTree(Path dir) throws Exception {
        Files.writeString(dir.resolve("a.txt"), "x", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("b.log"), "yy", StandardCharsets.UTF_8);
        Path sub = Files.createDirectory(dir.resolve("sub"));
        Files.writeString(sub.resolve("c.txt"), "zzz", StandardCharsets.UTF_8);
        return dir;
    }

    @Test
    void nativeProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(FileSearchProvider.class).getExtensions();
        assertTrue(names.contains("NATIVE"), "注册表必须含 NATIVE，实际 " + names);
        FileSearchProvider provider = ServiceProvider.of(FileSearchProvider.class).getExtension("native");
        assertNotNull(provider);
        assertEquals(NativeFileSearchProvider.class, provider.getClass());
        assertNull(ServiceProvider.of(FileSearchProvider.class).getExtension("no-such-search"),
                "未知实现必须返回 null");
    }

    @Test
    void searchesAllFilesRecursively(@TempDir Path dir) throws Exception {
        sampleTree(dir);
        FileSearchProvider provider = ServiceProvider.of(FileSearchProvider.class).getExtension("native");
        assertNotNull(provider);
        List<FileInfo> all = provider.searchFiles(FileSearchCriteria.builder().rootPath(dir.toString()).build());
        assertEquals(Set.of("a.txt", "b.log", "c.txt"),
                Set.copyOf(all.stream().map(FileInfo::name).toList()),
                "不限模式时必须递归到子目录列出全部文件，实际 " + all.stream().map(FileInfo::name).toList());
        assertTrue(all.stream().anyMatch(f -> "a.txt".equals(f.name()) && f.size() == 1),
                "a.txt 大小必须真实回读为 1 字节，实际 " + all);
    }

    @Test
    void namePatternFiltersByExtension(@TempDir Path dir) throws Exception {
        sampleTree(dir);
        FileSearchProvider provider = ServiceProvider.of(FileSearchProvider.class).getExtension("native");
        assertNotNull(provider);
        List<FileInfo> txt = provider.searchFiles(FileSearchCriteria.builder()
                .rootPath(dir.toString()).namePattern("*.txt").build());
        assertEquals(Set.of("a.txt", "c.txt"),
                Set.copyOf(txt.stream().map(FileInfo::name).toList()),
                "*.txt 模式必须只命中 txt 文件（含子目录），实际 " + txt.stream().map(FileInfo::name).toList());
    }

    @Test
    void missingRootReturnsEmptyList(@TempDir Path dir) throws Exception {
        sampleTree(dir);
        FileSearchProvider provider = ServiceProvider.of(FileSearchProvider.class).getExtension("native");
        assertNotNull(provider);
        List<FileInfo> none = provider.searchFiles(FileSearchCriteria.builder()
                .rootPath(dir.resolve("no-such-dir").toString()).build());
        assertTrue(none.isEmpty(), "根路径不存在必须返回空列表，不得抛错，实际 " + none);
    }
}
