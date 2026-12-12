package com.chua.filestorage.support.preview;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileStoragePreviewProvider} 门户测试：注册目录与文本预览真实产出。
 *
 * <p>门户入口 = SPI 按类简名取实现后 {@code supports}/{@code preview}。
 * 探针实测：注册表含 44 名、Text 实现支持 txt 且不支持 png、
 * 文本内容包进 {@code <pre>}、CSV 内容生成 {@code <table>}。</p>
 */
class FileStoragePreviewProviderTest {

    @Test
    void providersAreRegistered() {
        Set<String> names = ServiceProvider.of(FileStoragePreviewProvider.class).getExtensions();
        assertTrue(names.size() >= 37, "注册量必须至少 37 家，实际 " + names.size());
        Object text = ServiceProvider.of(FileStoragePreviewProvider.class).getExtension("TextPreviewProvider");
        assertNotNull(text, "按类简名 TextPreviewProvider 必须取到实例");
        Object csv = ServiceProvider.of(FileStoragePreviewProvider.class).getExtension("CsvPreviewProvider");
        assertNotNull(csv, "按类简名 CsvPreviewProvider 必须取到实例");
    }

    @Test
    void textPreviewRendersPreBlock() throws Exception {
        Object instance = ServiceProvider.of(FileStoragePreviewProvider.class).getExtension("TextPreviewProvider");
        assertNotNull(instance);
        FileStoragePreviewProvider provider = (FileStoragePreviewProvider) instance;
        assertTrue(provider.supports("txt", "text/plain"), "文本实现必须支持 txt");
        assertFalse(provider.supports("png", "image/png"), "文本实现不得声称支持 png");
        PreviewResult result = provider.preview(
                "hello preview".getBytes(StandardCharsets.UTF_8), "txt", "text/plain");
        assertNotNull(result, "预览结果必须非空");
        assertTrue(result.getHtmlContent().contains("<pre>hello preview</pre>"),
                "文本预览必须包进 pre 标签，实际 " + result.getHtmlContent());
    }

    @Test
    void csvPreviewRendersTable() throws Exception {
        Object instance = ServiceProvider.of(FileStoragePreviewProvider.class).getExtension("CsvPreviewProvider");
        assertNotNull(instance);
        FileStoragePreviewProvider provider = (FileStoragePreviewProvider) instance;
        assertTrue(provider.supports("csv", "text/csv"), "CSV 实现必须支持 csv");
        PreviewResult result = provider.preview(
                "a,b\n1,2".getBytes(StandardCharsets.UTF_8), "csv", "text/csv");
        assertNotNull(result, "预览结果必须非空");
        assertTrue(result.getHtmlContent().contains("<table>"),
                "CSV 预览必须生成 table，实际 " + result.getHtmlContent());
    }
}
