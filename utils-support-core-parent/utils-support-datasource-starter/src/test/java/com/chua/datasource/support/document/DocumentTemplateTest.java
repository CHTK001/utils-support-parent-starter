package com.chua.datasource.support.document;

import com.chua.common.support.lang.document.ColumnData;
import com.chua.common.support.lang.document.DocumentData;
import com.chua.common.support.lang.document.DocumentExportConfig;
import com.chua.common.support.lang.document.DocumentTemplate;
import com.chua.common.support.lang.document.DocumentTemplateType;
import com.chua.common.support.lang.document.TableData;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datasource.support.document.template.AbstractClasspathDocumentTemplate;
import com.chua.datasource.support.document.template.DefaultDocumentTemplate;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DocumentTemplate} 门户测试：五个内置模板对真实库表数据的渲染。
 *
 * <p>门户入口 = {@link DocumentTemplate#create(String)} / {@code create(枚举)}（SPI 按名取实现，
 * 无 @SpiDefault 时未知类型回落 DefaultDocumentTemplate）。断言落在业务结论上：
 * 注册表、五模板类型一致、枚举入口与 null 枚举归一、Markdown 含表名与列名、
 * HTML 含标题且文本型变量已转义（备注里的 {@code <name>} 不得原样进 HTML）。
 * 模板资源缺失时 {@link AbstractClasspathDocumentTemplate#loadTemplate} 显式抛
 * {@code IllegalStateException}，本测试据此锁定每个模板的 html/markdown 资源都真实存在。</p>
 */
class DocumentTemplateTest {

    private static DocumentData sample() {
        ColumnData id = ColumnData.builder().ordinalPosition(1).columnName("id").typeName("BIGINT")
                .columnSize(19).decimalDigits(0).nullable(false).primaryKey(true)
                .defaultValue(null).remark("primary key").build();
        ColumnData name = new ColumnData(2, "user_name", "VARCHAR", 64, null, true, false,
                "anon", "user <name> &");
        TableData table = TableData.builder().tableName("sys_user").remark("users table")
                .columns(List.of(id, name)).build();
        return DocumentData.builder().databaseName("testdb").productName("H2").productVersion("2.x")
                .title("用户表文档").version("1.0.0").tables(List.of(table)).build();
    }

    @Test
    void fiveTemplatesAreRegistered() {
        Set<String> names = ServiceProvider.of(DocumentTemplate.class).getExtensions();
        for (String name : new String[]{"DEFAULT", "SWAGGER", "AURORA", "STRIPE", "SCREW"}) {
            assertTrue(names.contains(name), "注册表必须含 " + name + "，实际 " + names);
        }
        for (String type : new String[]{"default", "swagger", "aurora", "stripe", "screw"}) {
            DocumentTemplate template = DocumentTemplate.create(type);
            assertNotNull(template, type + " 必须能 SPI 取到实现");
            assertEquals(type, template.getType(), type + " 的 getType 必须与注册名一致");
        }
    }

    @Test
    void enumEntryAndNullFallbackToDefault() {
        assertEquals("default", DocumentTemplate.create(DocumentTemplateType.DEFAULT).getType());
        assertEquals("swagger", DocumentTemplate.create(DocumentTemplateType.SWAGGER).getType());
        assertEquals(DefaultDocumentTemplate.class,
                DocumentTemplate.create((DocumentTemplateType) null).getClass(),
                "null 枚举必须归一为 DEFAULT");
        assertEquals(DefaultDocumentTemplate.class, DocumentTemplate.create("no-such-template").getClass(),
                "未知类型必须回落 DefaultDocumentTemplate（@SpiDefault），不得返回 null");
    }

    @Test
    void markdownRendersTableAndColumns() {
        DocumentData data = sample();
        DocumentExportConfig config = DocumentExportConfig.builder().build();
        for (String type : new String[]{"default", "swagger", "aurora", "stripe", "screw"}) {
            String markdown = DocumentTemplate.create(type).renderMarkdown(data, config);
            assertTrue(markdown.contains("sys_user"), type + " 的 Markdown 必须含表名");
            assertTrue(markdown.contains("user_name"), type + " 的 Markdown 必须含列名");
            assertTrue(markdown.contains("数据库设计文档") || markdown.contains("用户表文档"),
                    type + " 的 Markdown 必须含标题");
            assertFalse(markdown.contains("#tablesMarkdown#"),
                    type + " 的 Markdown 不得残留未替换的占位符");
        }
    }

    @Test
    void htmlRendersTitleAndEscapesRemark() {
        DocumentData data = sample();
        DocumentExportConfig config = DocumentExportConfig.builder().build();
        for (String type : new String[]{"default", "swagger", "aurora", "stripe", "screw"}) {
            String html = DocumentTemplate.create(type).renderHtml(data, config);
            assertTrue(html.contains("用户表文档"), type + " 的 HTML 必须含标题");
            assertFalse(html.contains("user <name>"),
                    type + " 的 HTML 不得原样带出未转义的备注尖括号（会截断版面或注入脚本）");
        }
    }
}
