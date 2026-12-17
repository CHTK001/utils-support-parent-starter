package com.chua.json.support;

import com.chua.common.support.lang.json.JsonPath;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JsonPath} 门户测试：一次性读与链式改的真实往返。
 *
 * <p>门户入口 = {@code JsonPath.getInstance()}（SPI 别名 {@code json}）。
 * 断言落在业务结论上：注册表、按路径读字符串与数值、存在性判定、数组长度、
 * 一次性 set/delete 真正改写文档、链式 parse().set().toJson() 真正生效，
 * 且改写不回污染原字符串（每次调用都从新文档出发）。</p>
 */
class JsonPathTest {

    private static final String JSON =
            "{\"store\":{\"book\":[{\"title\":\"A\",\"price\":8.95},{\"title\":\"B\",\"price\":12.99}]}}";

    @Test
    void jsonImplIsRegistered() {
        assertTrue(ServiceProvider.of(JsonPath.class).getExtensions().contains("JSON"),
                "注册表必须含 JSON，实际 " + ServiceProvider.of(JsonPath.class).getExtensions());
        JsonPath jp = JsonPath.getInstance();
        assertNotNull(jp);
        assertEquals(JsonPathImpl.class, jp.getClass());
    }

    @Test
    void readsValuesByPath() {
        JsonPath jp = JsonPath.getInstance();
        assertEquals("A", jp.read(JSON, "$.store.book[0].title"));
        assertEquals("B", jp.read(JSON, "$.store.book[1].title"));
        assertEquals(12.99, jp.read(JSON, "$.store.book[1].price", double.class), 0.001);
        assertEquals(2, jp.length(JSON, "$.store.book"), "book 数组长度必须为 2");
    }

    @Test
    void existenceChecksRealPaths() {
        JsonPath jp = JsonPath.getInstance();
        assertTrue(jp.isExist(JSON, "$.store.book[0]"));
        assertTrue(jp.isExist(JSON, "$.store.book[1].title"));
        assertFalse(jp.isExist(JSON, "$.store.nope"));
        assertFalse(jp.isExist(JSON, "$.missing.deep.path"));
    }

    @Test
    void setAndDeleteRewriteDocument() {
        JsonPath jp = JsonPath.getInstance();
        String updated = jp.set(JSON, "$.store.book[0].price", 35.0);
        assertEquals(35.0, jp.read(updated, "$.store.book[0].price", double.class), 0.001,
                "set 后读回必须为新价格");
        assertEquals("A", jp.read(updated, "$.store.book[0].title"), "set 不得改动其它字段");
        assertEquals(8.95, jp.read(JSON, "$.store.book[0].price", double.class), 0.001,
                "原文不得被 set 污染");

        String deleted = jp.delete(updated, "$.store.book[1]");
        assertEquals(1, jp.length(deleted, "$.store.book"), "delete 后数组必须只剩 1 本");
        assertFalse(jp.isExist(deleted, "$.store.book[1]"), "已删除路径不得再存在");
        assertEquals("A", jp.read(deleted, "$.store.book[0].title"));
    }

    @Test
    void chainedParseSetRoundTrips() {
        JsonPath jp = JsonPath.getInstance();
        String out = jp.parse(JSON)
                .set("$.store.book[0].price", 1.0)
                .delete("$.store.book[1]")
                .toJson();
        assertEquals(1, jp.length(out, "$.store.book"), "链式 delete 后必须只剩 1 本");
        assertEquals(1.0, jp.read(out, "$.store.book[0].price", double.class), 0.001,
                "链式 set 必须生效");
    }
}
