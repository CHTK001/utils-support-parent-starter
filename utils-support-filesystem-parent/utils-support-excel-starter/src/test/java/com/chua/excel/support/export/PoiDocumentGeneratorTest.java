package com.chua.excel.support.export;

import com.chua.common.support.export.ExportConfig;
import com.chua.common.support.export.ExportContext;
import com.chua.common.support.export.meta.DocumentMeta;
import com.chua.common.support.export.spi.DocumentGenerator;
import com.chua.common.support.spi.ServiceProvider;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DocumentGenerator} 门户测试：真实 xlsx 文档生成与回读。
 *
 * <p>门户口径：调用方只经 SPI 取实现，用
 * {@code generate(ExportContext, OutputStream)} 产出文档；断言落在
 * 「生成的字节能被 POI 重新打开，且表头与数据正确」。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PoiDocumentGeneratorTest {

    /**
     * 构造两行数据。
     *
     * @return 行数据
     */
    private static List<Object> rows() {
        List<Object> rows = new ArrayList<>();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("id", 1);
        first.put("name", "张三");
        rows.add(first);
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("id", 2);
        second.put("name", "李四");
        rows.add(second);
        return rows;
    }

    /**
     * 构造带两列的文档元数据。
     *
     * @return 元数据
     */
    private static DocumentMeta meta() {
        DocumentMeta meta = new DocumentMeta();
        meta.sheetName("data");
        meta.column("id").name("编号").order(0);
        meta.column("name").name("姓名").order(1);
        return meta;
    }

    /**
     * 注册表：poi / excel / xlsx 三个名称都能取到实现，格式与引擎信息完整。
     */
    @Test
    void registryExposesPoiGenerator() {
        ServiceProvider<DocumentGenerator> provider = ServiceProvider.of(DocumentGenerator.class);
        for (String name : new String[]{"poi", "excel", "xlsx"}) {
            DocumentGenerator generator = provider.getExtension(name);
            assertNotNull(generator, "名称未注册: " + name);
            Set<String> formats = generator.formats();
            assertNotNull(formats, "formats 不得为 null: " + name);
            assertFalse(formats.isEmpty(), "formats 不得为空: " + name);
            assertNotNull(generator.engine(), "engine 不得为 null: " + name);
            assertFalse(generator.engine().isBlank(), "engine 不得为空白: " + name);
        }
    }

    /**
     * 端到端：生成 xlsx 后必须能用 POI 打开，表头与两行数据都在。
     *
     * @throws Exception IO 异常
     */
    @Test
    void generatesReadableWorkbookWithHeaderAndRows() throws Exception {
        DocumentGenerator generator = ServiceProvider.of(DocumentGenerator.class).getExtension("xlsx");
        assertNotNull(generator);

        ExportContext context = new ExportContext(meta(), rows(), Map.of(), ExportConfig.EMPTY);
        byte[] bytes;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            generator.generate(context, out);
            bytes = out.toByteArray();
        }

        assertTrue(bytes.length > 0, "生成的文档不得为空");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertTrue(workbook.getNumberOfSheets() >= 1, "至少生成一个工作表");
            Sheet sheet = workbook.getSheetAt(0);

            // 表头行（默认 headerRow=1，从 0 开始索引时首行为 0）
            Row header = sheet.getRow(0);
            assertNotNull(header, "必须存在表头行");
            assertTrue(text(header, 0).contains("编号"), "表头首列应为「编号」，实际 " + text(header, 0));
            assertTrue(text(header, 1).contains("姓名"), "表头次列应为「姓名」，实际 " + text(header, 1));

            Row first = sheet.getRow(1);
            assertNotNull(first, "必须存在第一行数据");
            assertEquals("1", text(first, 0), "首行编号应为 1");
            assertEquals("张三", text(first, 1), "首行姓名应为 张三");

            Row second = sheet.getRow(2);
            assertNotNull(second, "必须存在第二行数据");
            assertEquals("2", text(second, 0), "次行编号应为 2");
            assertEquals("李四", text(second, 1), "次行姓名应为 李四");
        }
    }

    /**
     * 无列定义时必须显式报错：产出空文档会让调用方拿到「成功但没内容」的假结果。
     */
    @Test
    void missingColumnsFailsExplicitly() {
        DocumentGenerator generator = ServiceProvider.of(DocumentGenerator.class).getExtension("xlsx");
        assertNotNull(generator);

        ExportContext empty = new ExportContext(new DocumentMeta(), rows(), Map.of(), ExportConfig.EMPTY);
        Throwable failure = assertThrows(Throwable.class, () -> {
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                generator.generate(empty, out);
            }
        }, "没有列定义必须显式报错，不得产出空文档");
        assertNotNull(failure.getMessage(), "失败信息不得为空");
    }

    /**
     * 取单元格文本。
     *
     * @param row 行
     * @param col 列号
     * @return 文本
     */
    private static String text(Row row, int col) {
        Cell cell = row.getCell(col);
        if (cell == null) {
            return "";
        }
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> String.valueOf((long) cell.getNumericCellValue());
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            default -> "";
        };
    }
}
