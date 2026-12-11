package com.chua.pdf.support.export;

import com.chua.common.support.export.ExportConfig;
import com.chua.common.support.export.ExportContext;
import com.chua.common.support.export.meta.DocumentMeta;
import com.chua.common.support.export.spi.DocumentGenerator;
import com.chua.common.support.spi.ServiceProvider;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DocumentGenerator} 门户测试：PDFBox 真实生成。
 *
 * <p>门户入口 = {@code ServiceProvider.of(DocumentGenerator.class).getExtension(name)}；
 * 断言落在「生成的字节是合法 PDF，能被 PDFBox 重新打开，文本包含标题/表头/数据」。
 * 内容全部用 ASCII，避免本机缺少 CJK 字体导致抽取断言失真（真实中文渲染依赖
 * {@code chua.export.pdf.font} 指派的 TTF，未在本用例内验证）。</p>
 */
class PdfBoxDocumentGeneratorTest {

    private static List<Object> rows() {
        List<Object> rows = new ArrayList<>();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("id", 1);
        first.put("name", "Alice");
        rows.add(first);
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("id", 2);
        second.put("name", "Bob");
        rows.add(second);
        return rows;
    }

    private static DocumentMeta meta() {
        DocumentMeta meta = new DocumentMeta();
        meta.title("Employee Report");
        meta.column("id").name("ID").order(0);
        meta.column("name").name("NAME").order(1);
        return meta;
    }

    @Test
    void registryExposesPdfBoxGenerator() {
        ServiceProvider<DocumentGenerator> provider = ServiceProvider.of(DocumentGenerator.class);
        for (String name : new String[]{"pdfbox", "pdf"}) {
            DocumentGenerator generator = provider.getExtension(name);
            assertNotNull(generator, "PDF 转换器未注册: " + name);
            assertTrue(generator.formats().contains("pdf"), "formats 必须包含 pdf: " + name);
            assertEquals("pdfbox", generator.engine());
        }
    }

    @Test
    void generatesReadablePdfWithTitleHeaderAndRows() throws Exception {
        DocumentGenerator generator = ServiceProvider.of(DocumentGenerator.class).getExtension("pdf");
        assertNotNull(generator);

        byte[] bytes;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            generator.generate(new ExportContext(meta(), rows(), Map.of(), ExportConfig.EMPTY), out);
            bytes = out.toByteArray();
        }

        assertTrue(bytes.length > 0, "生成的 pdf 不能为空");
        assertTrue(new String(bytes, 0, 5, StandardCharsets.ISO_8859_1).startsWith("%PDF-"),
                "PDF 文件头必须是 %PDF-");

        try (PDDocument document = Loader.loadPDF(bytes)) {
            assertTrue(document.getNumberOfPages() >= 1, "至少一页");
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("Employee Report"), "标题必须出现在 PDF 文本里，实际:\n" + text);
            assertTrue(text.contains("ID"), "表头必须出现");
            assertTrue(text.contains("NAME"), "表头必须出现");
            assertTrue(text.contains("Alice"), "数据行必须出现");
            assertTrue(text.contains("Bob"), "数据行必须出现");
        }
    }
}
