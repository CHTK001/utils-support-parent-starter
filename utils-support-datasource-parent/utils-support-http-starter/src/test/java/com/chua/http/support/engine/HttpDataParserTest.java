package com.chua.http.support.engine;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 响应解析层测试：{@link HttpDataParser} 只负责「把传输层返回的原始报文解析成统一模型」。
 *
 * <p>覆盖对象行 / 数组行 / 列定义缺失补齐 / 错误信封 / 非 2xx / 非法 JSON / 空响应 /
 * ReturnResult 双层信封 / 受影响行数与批量结果。全部走真实 JSON 文本，不 mock 产品逻辑。</p>
 */
class HttpDataParserTest {

    private static HttpDataTransfer.RawResponse ok(String body) {
        return new HttpDataTransfer.RawResponse(200, body);
    }

    @Test
    void parseObjectRowsWithColumnsAndTotal() {
        HttpDataParser.ParsedResult result = HttpDataParser.parseQuery(ok(
                "{\"columns\":[\"id\",\"name\"],\"rows\":["
                        + "{\"id\":1,\"name\":\"A\"},{\"id\":2,\"name\":\"B\"}],\"total\":2}"));

        assertEquals(List.of("id", "name"), result.columns());
        assertEquals(2, result.rows().size());
        assertEquals(1, result.rows().get(0).get("id"));
        assertEquals("B", result.rows().get(1).get("name"));
        assertEquals(2L, result.total());
    }

    @Test
    void parseArrayRowsByColumnOrder() {
        HttpDataParser.ParsedResult result = HttpDataParser.parseQuery(ok(
                "{\"columns\":[\"id\",\"name\"],\"rows\":[[1,\"A\"],[2,\"B\"]]}"));

        assertEquals(2, result.rows().size());
        assertEquals(1, result.rows().get(0).get("id"));
        assertEquals("A", result.rows().get(0).get("name"));
        assertEquals(2L, result.total(), "缺少 total 时回落到行数");
    }

    @Test
    void parseRowsWithoutColumnsFallsBackToRowKeys() {
        HttpDataParser.ParsedResult result = HttpDataParser.parseQuery(ok(
                "{\"rows\":[{\"x\":1}]}"));

        assertTrue(result.columns().isEmpty());
        assertEquals(1, result.rows().size());
        assertEquals(1, result.rows().get(0).get("x"), "列定义缺失时按对象键补齐，不能静默丢行");
    }

    @Test
    void parseNullColumnValues() {
        HttpDataParser.ParsedResult result = HttpDataParser.parseQuery(ok(
                "{\"columns\":[\"id\",\"name\"],\"rows\":[{\"id\":3,\"name\":null}]}"));

        assertEquals(1, result.rows().size());
        assertEquals(3, result.rows().get(0).get("id"));
        assertTrue(result.rows().get(0).containsKey("name"));
        assertNull(result.rows().get(0).get("name"), "null 列保留键，值为 null");
    }

    @Test
    void parseReturnResultStyleEnvelope() {
        HttpDataParser.ParsedResult result = HttpDataParser.parseQuery(ok(
                "{\"code\":\"00000\",\"data\":{\"columns\":[\"a\"],\"rows\":[{\"a\":9}],\"total\":1}}"));

        assertEquals(List.of("a"), result.columns());
        assertEquals(9, result.rows().get(0).get("a"));
    }

    @Test
    void errorEnvelopeThrowsWithCode() {
        HttpDataParser.HttpDataException ex = assertThrows(HttpDataParser.HttpDataException.class,
                () -> HttpDataParser.parseQuery(ok("{\"error\":{\"code\":\"E1\",\"message\":\"boom\"}}")));
        assertEquals(200, ex.status());
        assertEquals("E1", ex.code());
        assertTrue(ex.getMessage().contains("boom"));
    }

    @Test
    void nonSuccessCodeWithSuccessFlagThrows() {
        HttpDataParser.HttpDataException ex = assertThrows(HttpDataParser.HttpDataException.class,
                () -> HttpDataParser.parseQuery(ok("{\"code\":\"500\",\"success\":false,\"msg\":\"denied\"}")));
        assertEquals("500", ex.code());
        assertTrue(ex.getMessage().contains("denied"));
    }

    @Test
    void non2xxCarriesStatusAndMessage() {
        HttpDataParser.HttpDataException ex = assertThrows(HttpDataParser.HttpDataException.class,
                () -> HttpDataParser.parseQuery(new HttpDataTransfer.RawResponse(500,
                        "{\"error\":{\"code\":\"SQL_ERROR\",\"message\":\"syntax error\"}}")));
        assertEquals(500, ex.status());
        assertEquals("SQL_ERROR", ex.code());
        assertTrue(ex.getMessage().contains("syntax error"));

        HttpDataParser.HttpDataException blank = assertThrows(HttpDataParser.HttpDataException.class,
                () -> HttpDataParser.parseQuery(new HttpDataTransfer.RawResponse(502, "")));
        assertEquals(502, blank.status());
        assertTrue(blank.getMessage().contains("502"));
    }

    @Test
    void invalidJsonAndEmptyBodyRejected() {
        HttpDataParser.HttpDataException invalid = assertThrows(HttpDataParser.HttpDataException.class,
                () -> HttpDataParser.parseQuery(ok("<html>not json</html>")));
        assertEquals("INVALID_JSON", invalid.code());

        HttpDataParser.HttpDataException empty = assertThrows(HttpDataParser.HttpDataException.class,
                () -> HttpDataParser.parseQuery(ok("   ")));
        assertEquals("EMPTY_RESPONSE", empty.code());
    }

    @Test
    void parseAffectedRows() {
        assertEquals(3, HttpDataParser.parseAffected(ok("{\"affectedRows\":3}")));
        assertEquals(0, HttpDataParser.parseAffected(ok("{}")), "缺失受影响行数按 0，不抛错");
    }

    @Test
    void parseBatchResults() {
        assertArrayEquals(new int[]{1, 0, 2}, HttpDataParser.parseBatch(ok("{\"batchResults\":[1,0,2]}")));
        assertArrayEquals(new int[]{4}, HttpDataParser.parseBatch(ok("{\"affectedRows\":4}")),
                "单条 affectedRows 回落到一组");
    }

    @Test
    void parsedResultIsReadOnly() {
        HttpDataParser.ParsedResult result = HttpDataParser.parseQuery(ok("{\"columns\":[\"a\"],\"rows\":[{\"a\":1}]}"));
        assertThrows(UnsupportedOperationException.class, () -> result.rows().get(0).put("b", 2),
                "行数据应只读，防止调用方篡改解析结果");
        assertThrows(UnsupportedOperationException.class, () -> result.columns().add("b"));
    }

    @Test
    void parseQueryRejectsNullRaw() {
        assertThrows(NullPointerException.class, () -> HttpDataParser.parseQuery(null));
    }
}
