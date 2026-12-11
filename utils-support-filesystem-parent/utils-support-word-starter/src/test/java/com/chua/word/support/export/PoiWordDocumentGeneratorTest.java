package com.chua.word.support.export;

import com.chua.common.support.export.ExportConfig;
import com.chua.common.support.export.ExportContext;
import com.chua.common.support.export.meta.DocumentMeta;
import com.chua.common.support.export.spi.DocumentGenerator;
import com.chua.common.support.spi.ServiceProvider;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DocumentGenerator} 门户测试：POI Word（docx）真实生成。
 *
 * <p>门户入口 = {@code ServiceProvider.of(DocumentGenerator.class).getExtension(name)}；
 * 断言落在「生成的字节是合法 docx，能被 POI 重新打开，标题/表头/数据行都在」。</p>
 */
class PoiWordDocumentGeneratorTest {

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
        meta.sheetName("Employee Report");
        meta.column("id").name("ID").order(0);
        meta.column("name").name("NAME").order(1);
        return meta;
    }

    @Test
    void registryExposesPoiWordGenerator() {
        ServiceProvider<DocumentGenerator> provider = ServiceProvider.of(DocumentGenerator.class);
        for (String name : new String[]{"poi-word", "word", "docx"}) {
            DocumentGenerator generator = provider.getExtension(name);
            assertNotNull(generator, "Word 转换器未注册: " + name);
            assertTrue(generator.formats().contains("docx"), "formats 必须包含 docx: " + name);
            assertEquals("poi-word", generator.engine());
        }
    }

    @Test
    void generatesReadableDocxWithTitleHeaderAndRows() throws Exception {
        DocumentGenerator generator = ServiceProvider.of(DocumentGenerator.class).getExtension("docx");
        assertNotNull(generator);

        byte[] bytes;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            generator.generate(new ExportContext(meta(), rows(), Map.of(), ExportConfig.EMPTY), out);
            bytes = out.toByteArray();
        }

        assertTrue(bytes.length > 0, "生成的 docx 不能为空");
        // docx 是 zip 容器，文件头必须是 PK
        assertEquals('P', (char) bytes[0]);
        assertEquals('K', (char) bytes[1]);

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            assertTrue(document.getParagraphs().stream()
                            .anyMatch(p -> p.getText().contains("Employee Report")),
                    "标题必须写入正文");

            List<XWPFTable> tables = document.getTables();
            assertFalse(tables.isEmpty(), "必须生成数据表格");
            XWPFTable table = tables.get(0);
            assertNotNull(table.getRow(0));
            assertEquals("ID", table.getRow(0).getCell(0).getText());
            assertEquals("NAME", table.getRow(0).getCell(1).getText());

            assertTrue(table.getRows().size() >= 3, "表头 + 两行数据，实际 " + table.getRows().size());
            assertEquals("1", table.getRow(1).getCell(0).getText());
            assertEquals("Alice", table.getRow(1).getCell(1).getText());
            assertEquals("2", table.getRow(2).getCell(0).getText());
            assertEquals("Bob", table.getRow(2).getCell(1).getText());
        }
    }
}
