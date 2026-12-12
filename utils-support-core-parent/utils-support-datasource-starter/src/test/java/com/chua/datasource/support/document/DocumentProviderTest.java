package com.chua.datasource.support.document;

import com.chua.common.support.lang.document.ColumnData;
import com.chua.common.support.lang.document.DocumentData;
import com.chua.common.support.lang.document.DocumentProvider;
import com.chua.common.support.lang.document.RelationshipData;
import com.chua.common.support.lang.document.TableData;
import com.chua.common.support.spi.ServiceProvider;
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
 * {@link DocumentProvider} 门户测试：markdown/html 真实渲染与关系图 JSON。
 *
 * <p>门户入口 = {@link DocumentProvider#create(String)}（SPI 按名取导出器）；
 * 模板实现（{@code DocumentTemplate}）在本模块（datasource-starter），
 * 故本测试类落在本模块。本机 classpath 必须含本模块 jar，
 * 否则模板为 null 会 NPE——这正是探针发现的真实依赖形态。
 * 断言落在「注册表、类型/扩展名、md 含标题与表与列、html 含表格、
 * 关系图 nodes/edges 结构、未知格式为 null」上。</p>
 */
class DocumentProviderTest {

    private static DocumentData sampleData() {
        return DocumentData.builder()
                .databaseName("demo_db").productName("H2").productVersion("2.2").url("jdbc:h2:mem:demo")
                .title("用户数据库设计").description("测试文档")
                .tables(List.of(
                        TableData.builder().tableName("users").schema("PUBLIC").remark("用户表").type("TABLE")
                                .columns(List.of(
                                        ColumnData.builder().ordinalPosition(1).columnName("id").typeName("BIGINT").columnSize(19).nullable(false).primaryKey(true).build(),
                                        ColumnData.builder().ordinalPosition(2).columnName("name").typeName("VARCHAR").columnSize(100).nullable(false).build(),
                                        ColumnData.builder().ordinalPosition(3).columnName("balance").typeName("DECIMAL").columnSize(18).decimalDigits(2).nullable(true).defaultValue("0").build()))
                                .exportedKeys(List.of(RelationshipData.builder()
                                        .fkTableName("orders").pkTableName("users").fkColumnName("user_id").pkColumnName("id")
                                        .updateRule("CASCADE").deleteRule("RESTRICT").build()))
                                .build(),
                        TableData.builder().tableName("orders").schema("PUBLIC").remark("订单表").type("TABLE")
                                .columns(List.of(
                                        ColumnData.builder().ordinalPosition(1).columnName("id").typeName("BIGINT").nullable(false).primaryKey(true).build(),
                                        ColumnData.builder().ordinalPosition(2).columnName("user_id").typeName("BIGINT").nullable(false).build()))
                                .importedKeys(List.of(RelationshipData.builder()
                                        .fkTableName("orders").pkTableName("users").fkColumnName("user_id").pkColumnName("id")
                                        .updateRule("CASCADE").deleteRule("RESTRICT").build()))
                                .build()))
                .build();
    }

    @Test
    void markdownAndHtmlProvidersAreRegistered() {
        Set<String> names = ServiceProvider.of(DocumentProvider.class).getExtensions();
        assertTrue(names.contains("MARKDOWN") && names.contains("HTML") && names.contains("BENCHMARK-HTML"),
                "注册表必须含 MARKDOWN/HTML/BENCHMARK-HTML，实际 " + names);
        DocumentProvider md = DocumentProvider.create("markdown");
        assertNotNull(md);
        assertEquals("markdown", md.getType());
        assertEquals(List.of(".md", ".markdown"), List.of(md.getExtensions()));
        assertEquals("html", DocumentProvider.create("html").getType());
        assertNull(DocumentProvider.create("no-such-format"), "未知格式必须返回 null");
    }

    @Test
    void markdownExportContainsTitleTablesAndColumns(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.md");
        DocumentProvider.create("markdown").export(sampleData(), out.toFile());
        String text = Files.readString(out, StandardCharsets.UTF_8);
        assertTrue(text.contains("用户数据库设计"), "md 必须含文档标题: " + text);
        assertTrue(text.contains("demo_db"), "md 必须含数据库名");
        assertTrue(text.contains("users"), "md 必须含表名");
        assertTrue(text.contains("balance"), "md 必须含列名");
        assertTrue(text.contains("DECIMAL"), "md 必须含列类型");
        assertTrue(text.contains("18"), "md 必须含类型大小");
    }

    @Test
    void htmlExportContainsTableMarkup(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.html");
        DocumentProvider.create("html").export(sampleData(), out.toFile());
        String text = Files.readString(out, StandardCharsets.UTF_8);
        assertTrue(text.contains("用户数据库设计"), "html 必须含标题");
        assertTrue(text.toLowerCase().contains("<table"), "html 必须含表格标签");
        assertTrue(text.contains("users"), "html 必须含表名");
        assertTrue(text.length() > 1000, "html 必须为完整模板渲染而非空壳，长度 " + text.length());
    }

    @Test
    void relationshipJsonHasNodesAndEdges() {
        String json = DocumentProvider.toRelationshipJson(sampleData());
        assertTrue(json.contains("\"nodes\""), "关系图必须含 nodes: " + json);
        assertTrue(json.contains("\"edges\""), "关系图必须含 edges");
        assertTrue(json.contains("\"id\":\"users\""), "节点必须含 users");
        assertTrue(json.contains("\"pk\":[\"id\"]"), "users 节点主键必须为 id");
        assertTrue(json.contains("\"fk\":[\"user_id\"]"), "orders 节点外键必须为 user_id");
        assertTrue(json.contains("\"from\":\"orders\"") && json.contains("\"to\":\"users\""),
                "边必须从 orders 指向 users");
        assertTrue(json.contains("CASCADE") && json.contains("RESTRICT"), "边必须带更新/删除规则");
    }
}
