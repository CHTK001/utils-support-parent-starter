package com.chua.common.support.file.txtractor;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TextExtractor} 门户测试（common-starter 内置 csv/txt 实现部分）。
 *
 * <p>门户入口 = {@link TextExtractor#create(String)} 与 {@link TextExtractor#auto(File)}。
 * 本模块只内置 csv/txt 两实现（pdf/docx/tika 在各自 starter，真实提取由对应模块的
 * 门户测试覆盖）；断言落在业务结论上：注册表、create 未知类型显式抛错、
 * auto 按后缀分派到内置实现、txt/csv 真实文件提取内容、未知格式在无 tika 时显式失败
 * （不得静默返回空文本冒充成功）。</p>
 */
class TextExtractorTest {

    @Test
    void builtinCsvTxtAreRegistered() {
        Set<String> names = ServiceProvider.of(TextExtractor.class).getExtensions();
        assertTrue(names.contains("CSV"), "注册表必须含 CSV，实际 " + names);
        assertTrue(names.contains("TXT"), "注册表必须含 TXT，实际 " + names);
        assertEquals("csv", TextExtractor.create("csv").type());
        assertEquals("txt", TextExtractor.create("txt").type());
        assertThrows(IllegalArgumentException.class, () -> TextExtractor.create("no-such-format"),
                "未知类型必须显式抛 IllegalArgumentException");
    }

    @Test
    void txtFileExtractsFullText(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("note.txt");
        Files.writeString(file, "line-one\nline-two\n", StandardCharsets.UTF_8);
        TextExtractor extractor = TextExtractor.auto(file.toFile());
        assertEquals("txt", extractor.type(), "auto 必须按 .txt 后缀分派到 txt 实现");
        assertEquals("line-one\nline-two\n", extractor.extractFullText(file.toFile()));
        List<TextExtractResult> results = extractor.extractText(file.toFile());
        assertEquals(1, results.size());
        assertEquals("note.txt", results.get(0).sourceFile());
    }

    @Test
    void csvFileExtractsTabSeparatedRows(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("data.csv");
        Files.writeString(file, "a,b\n1,2\n", StandardCharsets.UTF_8);
        TextExtractor extractor = TextExtractor.auto(file.toFile());
        assertEquals("csv", extractor.type(), "auto 必须按 .csv 后缀分派到 csv 实现");
        String full = extractor.extractFullText(file.toFile());
        assertTrue(full.contains("a\tb"), "表头必须制表符拼接，实际 [" + full.replace("\n", "\\n").replace("\t", "\\t") + "]");
        assertTrue(full.contains("1\t2"), "数据行必须制表符拼接");
    }

    @Test
    void autoUnknownExtensionFailsWithoutTika(@TempDir Path dir) throws Exception {
        // 本模块 classpath 无 tika 实现兜底时，未知后缀必须显式失败，不得静默返回空文本
        Path file = dir.resolve("blob.bin");
        Files.writeString(file, "whatever", StandardCharsets.UTF_8);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> TextExtractor.auto(file.toFile()));
        assertTrue(ex.getMessage() != null && ex.getMessage().contains("tika"),
                "失败信息必须点明缺 tika 实现，实际 " + ex.getMessage());
        assertThrows(NullPointerException.class, () -> TextExtractor.auto(null),
                "auto(null) 必须显式拒绝");
        assertNotNull(File.class);
    }
}
