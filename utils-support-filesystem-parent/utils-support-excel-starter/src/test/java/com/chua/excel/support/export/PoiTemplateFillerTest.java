package com.chua.excel.support.export;

import com.chua.common.support.export.TemplateContext;
import com.chua.common.support.export.spi.TemplateFiller;
import com.chua.common.support.spi.ServiceProvider;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TemplateFiller} 门户测试：真实 xlsx 模板的占位符替换。
 *
 * <p>门户口径：调用方只经 SPI 取实现，用 {@code fill(context, templateIn, out)} 填充；
 * 断言落在「写出的工作簿里占位符被替换成真实数据」，不测内部块收集/行漂移算法。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PoiTemplateFillerTest {

    /**
     * 注册表：本模块注册的三个名称（poi / excel / xlsx）都能取到实现，格式与引擎信息完整。
     */
    @Test
    void registryExposesPoiFiller() {
        ServiceProvider<TemplateFiller> provider = ServiceProvider.of(TemplateFiller.class);
        for (String name : new String[]{"poi", "excel", "xlsx"}) {
            TemplateFiller filler = provider.getExtension(name);
            assertNotNull(filler, "名称未注册: " + name);
            Set<String> formats = filler.formats();
            assertNotNull(formats, "formats 不得为 null: " + name);
            assertFalse(formats.isEmpty(), "formats 不得为空: " + name);
            assertNotNull(filler.engine(), "engine 不得为 null: " + name);
            assertFalse(filler.engine().isBlank(), "engine 不得为空白: " + name);
        }
    }

    /**
     * 标量占位符：单元格里的 {@code {{name}}} 必须被替换，其它文本保持不变。
     *
     * @throws Exception IO 异常
     */
    @Test
    void fillsScalarPlaceholdersInCells() throws Exception {
        byte[] template = template("你好 {{name}}", "编号 {{id}}", "无占位符");
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("name", "张三");
        variables.put("id", 42);

        byte[] filled = fill(template, new TemplateContext(null, variables, null, null, null));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(filled))) {
            Sheet sheet = workbook.getSheetAt(0);
            assertEquals("你好 张三", text(sheet, 0, 0), "标量占位符必须被替换");
            assertEquals("编号 42", text(sheet, 0, 1), "数字变量必须按其文本形式写入");
            assertEquals("无占位符", text(sheet, 0, 2), "无占位符的单元格必须原样保留");
        }
    }

    /**
     * 嵌套路径：{@code {{user.name}}} 必须按点号逐级取值。
     *
     * @throws Exception IO 异常
     */
    @Test
    void fillsNestedPathPlaceholders() throws Exception {
        byte[] template = template("{{user.name}}@{{user.city}}", null, null);

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("name", "李四");
        user.put("city", "成都");
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("user", user);

        byte[] filled = fill(template, new TemplateContext(null, variables, null, null, null));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(filled))) {
            assertEquals("李四@成都", text(workbook.getSheetAt(0), 0, 0),
                    "嵌套路径必须逐级取值");
        }
    }

    /**
     * 缺变量时不抛异常：未提供的占位符保持原样或留空，但不能让整份文档写不出来。
     *
     * @throws Exception IO 异常
     */
    @Test
    void missingVariableDoesNotBreakDocument() throws Exception {
        byte[] template = template("值={{missing}}", null, null);

        byte[] filled = fill(template, new TemplateContext(null, Map.of(), null, null, null));

        assertTrue(filled.length > 0, "缺变量时仍必须产出工作簿");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(filled))) {
            String cell = text(workbook.getSheetAt(0), 0, 0);
            assertNotNull(cell, "单元格不得为 null");
            assertFalse(cell.contains("{{"), "不得把未解析的占位符原样留在成品里: " + cell);
        }
    }

    /**
     * 用给定文本构造单行 xlsx 模板。
     *
     * @param texts 各列文本
     * @return 模板字节
     * @throws Exception IO 异常
     */
    private static byte[] template(String... texts) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("t");
            Row row = sheet.createRow(0);
            for (int i = 0; i < texts.length; i++) {
                if (texts[i] == null) {
                    continue;
                }
                Cell cell = row.createCell(i);
                cell.setCellValue(texts[i]);
            }
            workbook.write(out);
            return out.toByteArray();
        }
    }

    /**
     * 调用 SPI 实现填充。
     *
     * @param template 模板
     * @param context  上下文
     * @return 填充后的工作簿
     * @throws Exception IO 异常
     */
    private static byte[] fill(byte[] template, TemplateContext context) throws Exception {
        TemplateFiller filler = ServiceProvider.of(TemplateFiller.class).getExtension("xlsx");
        assertNotNull(filler);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            filler.fill(context, new ByteArrayInputStream(template), out);
            return out.toByteArray();
        }
    }

    /**
     * 取单元格文本。
     *
     * @param sheet 工作表
     * @param row   行号
     * @param col   列号
     * @return 文本（缺失返回空串）
     */
    private static String text(Sheet sheet, int row, int col) {
        Row sheetRow = sheet.getRow(row);
        assertNotNull(sheetRow, "行不存在: " + row);
        Cell cell = sheetRow.getCell(col);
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
