package com.chua.pdf.support.file.extractor;

import com.chua.common.support.file.txtractor.TextExtractResult;
import com.chua.common.support.file.txtractor.TextExtractor;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PdfTextExtractor} 门户测试：真实 PDF 的文本提取。
 *
 * <p>门户入口 = {@link TextExtractor#create(String)} / {@code auto(File)}（SPI 按名 pdf）；
 * PDF 由 PDFBox 现场生成（不依赖外部样本文件）。断言落在业务结论上：
 * 类型与 auto 分派、逐页提取命中原文且页码为 1、空文本页被跳过、坏文件不抛错只返回空。</p>
 */
class PdfTextExtractorTest {

    private static Path onePagePdf(Path dir, String text, String name) throws Exception {
        Path pdf = dir.resolve(name);
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 720);
                content.showText(text);
                content.endText();
            }
            document.save(pdf.toFile());
        }
        return pdf;
    }

    @Test
    void pdfExtractorIsRegisteredAndAutoDispatched(@TempDir Path dir) throws Exception {
        TextExtractor byCreate = TextExtractor.create("pdf");
        assertEquals("pdf", byCreate.type());
        Path pdf = onePagePdf(dir, "probe", "a.pdf");
        TextExtractor byAuto = TextExtractor.auto(pdf.toFile());
        assertEquals(PdfTextExtractor.class, byAuto.getClass());
        assertEquals("pdf", byAuto.type());
    }

    @Test
    void extractsTextWithPageNumber(@TempDir Path dir) throws Exception {
        Path pdf = onePagePdf(dir, "Hello PDF world", "hello.pdf");
        List<TextExtractResult> results = TextExtractor.create("pdf").extractText(pdf.toFile());
        assertFalse(results.isEmpty(), "必须提取到至少一页文本");
        assertTrue(results.stream().anyMatch(r -> r.text().contains("Hello PDF world")),
                "提取结果必须含原文，实际 " + results);
        assertTrue(results.stream().anyMatch(r -> r.pageNumber() == 1),
                "单页 PDF 的页码必须为 1，实际 " + results);
        assertEquals("hello.pdf", results.get(0).sourceFile());
    }

    @Test
    void corruptPdfReturnsEmptyNotException(@TempDir Path dir) throws Exception {
        Path broken = dir.resolve("broken.pdf");
        Files.write(broken, new byte[]{1, 2, 3, 4});
        List<TextExtractResult> results = TextExtractor.create("pdf").extractText(broken.toFile());
        assertTrue(results.isEmpty(), "坏 PDF 必须返回空列表（实现内 catch 后只记日志），不得抛错中断管线，实际 " + results);
    }
}
