package com.chua.word.support.file.extractor;

import com.chua.common.support.file.txtractor.TextExtractResult;
import com.chua.common.support.file.txtractor.TextExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link WordTextExtractor} 门户测试：真实 docx 的段落文本提取。
 *
 * <p>门户入口 = {@link TextExtractor#create(String)} / {@code auto(File)}（SPI 名 docx/doc 共用同一实现）；
 * docx 由 POI 现场生成（不依赖外部样本）。断言落在业务结论上：
 * docx/doc 双别名同一实现、auto 分派、两段落合并命中原文、坏文件不抛错只返回空章节结果。</p>
 *
 * <p>注：POI 版本兼容由模块 pom 的 poi-ooxml 传递决定；本机探针用 5.5.1 + commons-io 2.20 组合验证过。</p>
 */
class WordTextExtractorTest {

    private static Path docxWithParagraphs(Path dir, String name) throws Exception {
        Path docx = dir.resolve(name);
        try (XWPFDocument document = new XWPFDocument();
             FileOutputStream out = new FileOutputStream(docx.toFile())) {
            XWPFParagraph first = document.createParagraph();
            XWPFRun firstRun = first.createRun();
            firstRun.setText("First paragraph hello");
            XWPFParagraph second = document.createParagraph();
            XWPFRun secondRun = second.createRun();
            secondRun.setText("Second paragraph world");
            document.write(out);
        }
        return docx;
    }

    @Test
    void docxAndDocAliasesShareOneImplementation() {
        TextExtractor byDocx = TextExtractor.create("docx");
        TextExtractor byDoc = TextExtractor.create("doc");
        assertEquals("docx", byDocx.type());
        assertEquals(WordTextExtractor.class, byDocx.getClass());
        assertEquals(byDocx.getClass(), byDoc.getClass(), "docx/doc 必须是同一实现类的两个别名");
    }

    @Test
    void extractsParagraphsFromRealDocx(@TempDir Path dir) throws Exception {
        Path docx = docxWithParagraphs(dir, "memo.docx");
        TextExtractor extractor = TextExtractor.auto(docx.toFile());
        assertEquals("docx", extractor.type(), "auto 必须按 .docx 后缀分派到 docx 实现");
        List<TextExtractResult> results = extractor.extractText(docx.toFile());
        assertFalse(results.isEmpty(), "必须提取到段落结果");
        String full = extractor.extractFullText(docx.toFile());
        assertTrue(full.contains("First paragraph hello"), "第一段必须命中，实际 [" + full + "]");
        assertTrue(full.contains("Second paragraph world"), "第二段必须命中，实际 [" + full + "]");
    }

    @Test
    void corruptDocxReturnsEmptyNotException(@TempDir Path dir) throws Exception {
        Path broken = dir.resolve("broken.docx");
        Files.write(broken, new byte[]{1, 2, 3, 4});
        List<TextExtractResult> results = TextExtractor.create("docx").extractText(broken.toFile());
        assertTrue(results.isEmpty(),
                "坏 docx 必须返回空列表（与 PdfTextExtractor 同口径，只记日志不抛错），实际 " + results);
    }
}
