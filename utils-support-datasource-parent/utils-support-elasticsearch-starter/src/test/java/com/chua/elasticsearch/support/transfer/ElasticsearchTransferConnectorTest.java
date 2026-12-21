package com.chua.elasticsearch.support.transfer;

import com.chua.common.support.lang.datasource.transfer.JsonText;
import com.chua.common.support.lang.datasource.transfer.SqlStatements;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnectors;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Elasticsearch 转换器门户测试：Query DSL / bulk / 条件更新与条件删除的双向转换。
 *
 * <p>断言解析后的 JSON 结构而不是字符串顺序（JSON 对象顺序无业务含义）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ElasticsearchTransferConnectorTest {

    /**
     * 门户取到的转换器。
     */
    private static final SqlTransferConnector CONNECTOR = SqlTransferConnectors.of("es");

    @Test
    void portalRegistersEs() {
        assertTrue(SqlTransferConnectors.supports("es"));
        assertEquals("es", CONNECTOR.language());
        assertTrue(CONNECTOR.capability().select());
    }

    @Test
    @SuppressWarnings("unchecked")
    void selectRendersSearchBody() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select id, name from user where age >= 18 order by age desc limit 10");
        Map<String, Object> body = JsonText.parseObject(result.statement());
        Map<String, Object> range = (Map<String, Object>) ((Map<String, Object>) body.get("query"))
                .get("range");
        assertEquals(18L, ((Map<String, Object>) range.get("age")).get("gte"));
        assertEquals(10L, body.get("size"));
        assertEquals(java.util.List.of("id", "name"), body.get("_source"));
        assertEquals("SELECT id, name FROM _ WHERE age >= 18 ORDER BY age DESC LIMIT 10",
                CONNECTOR.toSql(result));
    }

    @Test
    void insertRendersBulkNdjsonAndRoundTrips() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "insert into user (id, name) values (1, 'tom')");
        assertEquals("{\"index\":{\"_index\":\"user\"}}\n{\"id\":1,\"name\":\"tom\"}",
                result.statement());
        assertEquals("INSERT INTO user (id, name) VALUES (1, 'tom')", CONNECTOR.toSql(result));
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateRendersUpdateByQueryAndRoundTrips() {
        String sql = "update user set name = 'jerry' where id = 1";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        Map<String, Object> body = JsonText.parseObject(result.statement());
        assertTrue(body.containsKey("script"));
        assertEquals("UPDATE _ SET name = 'jerry' WHERE id = 1", CONNECTOR.toSql(result));
    }

    @Test
    void deleteRendersDeleteByQueryAndRoundTrips() {
        String sql = "delete from user where id = 1";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        assertEquals("{\"query\":{\"term\":{\"id\":1}}}", result.statement());
        assertEquals("DELETE FROM _ WHERE id = 1", CONNECTOR.toSql(result));
    }

    @Test
    void nestedAndLikeAndInRenderAsBoolAndWildcard() {
        SqlTransferResult result = CONNECTOR.translateSql(
                "select * from user where name like 'to%' and id in (1, 2)");
        String dsl = result.statement();
        assertTrue(dsl.contains("\"wildcard\""));
        assertTrue(dsl.contains("\"terms\""));
    }

    @Test
    void conditionTreeBuildsSdkQueryThroughThePortal() {
        SqlTransferStatement statement = SqlStatements.parse(
                "select * from user where age >= 18 and id in (1, 2)");
        Query query = ((ElasticsearchTransferConnector) CONNECTOR).toQuery(statement.where());
        assertEquals("Bool", query._kind().name());
    }

    @Test
    void reverseSearchAndDeleteByShape() {
        SqlTransferStatement search = CONNECTOR.reverse(
                "{\"query\":{\"term\":{\"id\":1}},\"size\":5}");
        assertEquals(SqlTransferStatement.Type.SELECT, search.type());
        SqlTransferStatement delete = CONNECTOR.reverse("{\"query\":{\"term\":{\"id\":1}}}");
        assertEquals(SqlTransferStatement.Type.DELETE, delete.type());
        assertEquals("DELETE FROM _ WHERE id = 1", SqlStatements.write(delete));
    }

    @Test
    @SuppressWarnings("unchecked")
    void countGroupByRendersAggsAndRoundTrips() {
        String sql = "select id, count(*) as c from t group by id order by c desc limit 5";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        Map<String, Object> body = JsonText.parseObject(result.statement());
        assertEquals(0L, body.get("size"));
        Map<String, Object> idBucket = (Map<String, Object>)
                ((Map<String, Object>) body.get("aggs")).get("id");
        Map<String, Object> terms = (Map<String, Object>) idBucket.get("terms");
        assertEquals("id", terms.get("field"));
        assertEquals(5L, terms.get("size"));
        assertEquals(Map.of("c", "desc"), terms.get("order"));
        Map<String, Object> count = (Map<String, Object>)
                ((Map<String, Object>) idBucket.get("aggs")).get("c");
        assertTrue(count.containsKey("value_count"));
        assertEquals("SELECT id, COUNT(*) AS c FROM _ GROUP BY id ORDER BY c DESC LIMIT 5",
                CONNECTOR.toSql(result));
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiColumnGroupByNestsTermsAndRoundTrips() {
        String sql = "select a, b, count(*) as c from t group by a, b order by a asc";
        SqlTransferResult result = CONNECTOR.translateSql(sql);
        Map<String, Object> aggs = (Map<String, Object>)
                JsonText.parseObject(result.statement()).get("aggs");
        Map<String, Object> aBucket = (Map<String, Object>) aggs.get("a");
        Map<String, Object> aTerms = (Map<String, Object>) aBucket.get("terms");
        assertEquals(Map.of("_key", "asc"), aTerms.get("order"));
        Map<String, Object> sub = (Map<String, Object>) aBucket.get("aggs");
        assertTrue(sub.containsKey("b"));
        assertEquals("SELECT a, b, COUNT(*) AS c FROM _ GROUP BY a, b ORDER BY a ASC",
                CONNECTOR.toSql(result));
    }

    @Test
    void aggregateHavingIsRejected() {
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select id, count(*) as c from t group by id having count(*) > 1"));
    }

    @Test
    void scalarFunctionProjectionAndWhereFunctionAreRejected() {
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select lower(name) as n from t"));
        assertThrows(UnsupportedOperationException.class, () -> CONNECTOR.translateSql(
                "select * from t where lower(name) = 'tom'"));
    }
}
