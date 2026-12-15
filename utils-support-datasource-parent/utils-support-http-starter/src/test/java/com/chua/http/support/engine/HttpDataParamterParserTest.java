package com.chua.http.support.engine;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 参数解析层测试：{@link HttpDataParamterParser} 只负责「把连接串 / SQL 模板 / 绑定值解析成统一模型」。
 *
 * <p>四层职责分离口径（用户定版）：采集 {@link HttpDataCollector}、传输 {@link HttpDataTransfer}、
 * 解析 {@link HttpDataParser}、参数解析 {@link HttpDataParamterParser}、格式转换 {@link HttpDataConverter}。
 * 本类只断言参数解析层的业务结论，不 mock 产品逻辑。</p>
 */
class HttpDataParamterParserTest {

    @Test
    void parsePlainHttpUrl() {
        HttpDataParamterParser.ParsedDataSource ds = HttpDataParamterParser.parseDataSource(
                "http://127.0.0.1:8080/shop?timeout=1500", "u1", "p1");

        assertEquals("http://127.0.0.1:8080", ds.baseUrl(), "baseUrl 不带库名与查询串");
        assertEquals("shop", ds.database(), "库名取路径第一段");
        assertEquals("u1", ds.username(), "显式用户名优先");
        assertEquals("p1", ds.password(), "显式密码优先");
        assertEquals(1500, ds.timeoutMs(), "timeout 参数生效");
    }

    @Test
    void parseJdbcHttpUrlAndKeepQuery() {
        HttpDataParamterParser.ParsedDataSource ds = HttpDataParamterParser.parseDataSource(
                "jdbc:https://api.example.com/warehouse/extra?a=1&b=2", null, null);

        assertEquals("https://api.example.com", ds.baseUrl(), "jdbc: 前缀被剥掉，https 保留");
        assertEquals("warehouse", ds.database(), "库名取第一段路径，后续路径段忽略");
        assertEquals("1", ds.query().get("a"));
        assertEquals("2", ds.query().get("b"));
    }

    @Test
    void resolveCredentialsFromQueryWhenNotExplicit() {
        HttpDataParamterParser.ParsedDataSource ds = HttpDataParamterParser.parseDataSource(
                "http://h:1/db?user=fromQuery&password=pw", null, null);

        assertEquals("fromQuery", ds.username());
        assertEquals("pw", ds.password());
    }

    @Test
    void rejectNonHttpScheme() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> HttpDataParamterParser.parseDataSource("jdbc:mysql://127.0.0.1:3306/monitordb", null, null));
        assertTrue(ex.getMessage().contains("http"), "错误信息应说明只支持 http/https: " + ex.getMessage());
    }

    @Test
    void rejectMissingHost() {
        assertThrows(IllegalArgumentException.class,
                () -> HttpDataParamterParser.parseDataSource("http://", null, null));
        assertThrows(IllegalArgumentException.class,
                () -> HttpDataParamterParser.parseDataSource("https:///db", null, null));
    }

    @Test
    void timeoutKeysPrecedenceAndFallback() {
        assertEquals(900, HttpDataParamterParser.parseDataSource(
                "http://h:1/db?timeout=1500&timeoutMs=900", null, null).timeoutMs(),
                "timeoutMs 优先于 timeout");
        assertEquals(2000, HttpDataParamterParser.parseDataSource(
                "http://h:1/db?connectTimeout=2000", null, null).timeoutMs());
        assertEquals(3000, HttpDataParamterParser.parseDataSource(
                "http://h:1/db?socketTimeout=3000", null, null).timeoutMs());
        assertEquals(30_000, HttpDataParamterParser.parseDataSource(
                "http://h:1/db?timeout=abc", null, null).timeoutMs(),
                "非法超时值回落缺省 30000，不把连接串错误放大成装配失败");
    }

    @Test
    void classifySqlByFirstKeyword() {
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.QUERY,
                HttpDataParamterParser.classify("  select * from t"));
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.QUERY,
                HttpDataParamterParser.classify("with x as (select 1) select * from x"));
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.QUERY,
                HttpDataParamterParser.classify("PRAGMA table_info('t')"));
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.QUERY,
                HttpDataParamterParser.classify("((select 1))"),
                "前导括号必须被跳过");
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.UPDATE,
                HttpDataParamterParser.classify("insert into t values(1)"));
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.UPDATE,
                HttpDataParamterParser.classify("DELETE FROM t"));
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.UPDATE,
                HttpDataParamterParser.classify(""),
                "空语句按写语句处理，交给传输层报错");
    }

    @Test
    void parseSqlKeepsOrderedParams() {
        HttpDataParamterParser.ParsedSql parsed = HttpDataParamterParser.parseSql("  select * from t where id=? and name=? ", 7, null);

        assertEquals("select * from t where id=? and name=?", parsed.sql(), "SQL 两端空白被裁剪");
        assertEquals(List.of(7, "x"), List.of(parsed.params().get(0), "x"), "第一个参数原样保留");
        assertNull(parsed.params().get(1), "null 参数按位置保留，不能被丢弃");
        assertEquals(HttpDataParamterParser.ParsedSql.Kind.QUERY, parsed.kind());
        assertEquals(2, parsed.params().size());
    }

    @Test
    void parseSqlWithoutParamsYieldsEmptyList() {
        HttpDataParamterParser.ParsedSql parsed = HttpDataParamterParser.parseSql("update t set a=1", (Object[]) null);
        assertTrue(parsed.params().isEmpty(), "无参 SQL 的参数列表为空而不是 null");
    }

    @Test
    void parsedDataSourceExposesImmutableQuery() {
        Map<String, String> query = HttpDataParamterParser.parseDataSource("http://h:1/db?a=1", null, null).query();
        assertThrows(UnsupportedOperationException.class, () -> query.put("b", "2"), "查询参数映射应为只读");
    }
}
