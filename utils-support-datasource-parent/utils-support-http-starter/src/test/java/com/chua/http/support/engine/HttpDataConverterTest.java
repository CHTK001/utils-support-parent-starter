package com.chua.http.support.engine;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 数据格式转换层测试：{@link HttpDataConverter} 只负责「入参转线缆值 / 出参归一 / 行映射实体」。
 *
 * <p>不 mock 产品逻辑；实体映射用真实反射路径（{@code ReflectUtils}）。</p>
 */
class HttpDataConverterTest {

    /** 行映射实体：字段名驼峰，列名下划线。 */
    public static class Row {
        private Integer userId;
        private String name;
        private Boolean active;
        private Long amount;

        public Integer getUserId() {
            return userId;
        }

        public String getName() {
            return name;
        }

        public Boolean getActive() {
            return active;
        }

        public Long getAmount() {
            return amount;
        }
    }

    private enum Level { HIGH, LOW }

    @Test
    void wireValueKeepsJsonPrimitives() {
        assertEquals("abc", HttpDataConverter.toWireValue("abc"));
        assertEquals(12, HttpDataConverter.toWireValue(12));
        assertEquals(1.5d, HttpDataConverter.toWireValue(1.5d));
        assertEquals(Boolean.TRUE, HttpDataConverter.toWireValue(Boolean.TRUE));
        assertNull(HttpDataConverter.toWireValue(null), "null 原样返回，不转成字符串 null");
    }

    @Test
    void wireValueEncodesBytesTemporalEnumUuid() {
        byte[] bytes = {1, 2, 3};
        Object tagged = HttpDataConverter.toWireValue(bytes);
        assertInstanceOf(Map.class, tagged, "byte[] 必须打 $bytes 标记，不能 toString");
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) tagged;
        assertArrayEquals(bytes, Base64.getDecoder().decode(String.valueOf(map.get("$bytes"))));

        assertEquals("HIGH", HttpDataConverter.toWireValue(Level.HIGH), "枚举转 name");
        UUID uuid = UUID.randomUUID();
        assertEquals(uuid.toString(), HttpDataConverter.toWireValue(uuid));

        java.sql.Date sqlDate = java.sql.Date.valueOf("2024-01-02");
        assertEquals("2024-01-02", HttpDataConverter.toWireValue(sqlDate), "日期只保留日期部分");
        assertEquals("2024-01-02T03:04:05",
                HttpDataConverter.toWireValue(java.sql.Timestamp.valueOf("2024-01-02 03:04:05")),
                "时间戳转 ISO 本地时间");
        assertEquals("2024-01-02", HttpDataConverter.toWireValue(LocalDate.parse("2024-01-02")));
        assertEquals("2024-01-02T03:04:05", HttpDataConverter.toWireValue(LocalDateTime.parse("2024-01-02T03:04:05")));
    }

    @Test
    void wireValueRecursesCollectionsAndMaps() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("id", 1);
        source.put("when", java.sql.Date.valueOf("2024-05-06"));
        source.put("tags", List.of("a", "b"));
        @SuppressWarnings("unchecked")
        Map<String, Object> wire = (Map<String, Object>) HttpDataConverter.toWireValue(source);

        assertEquals(1, wire.get("id"));
        assertEquals("2024-05-06", wire.get("when"), "嵌套值同样走线缆转换");
        assertEquals(List.of("a", "b"), wire.get("tags"));
    }

    @Test
    void toWireParamsMapsEachValueInOrder() {
        List<Object> wire = HttpDataConverter.toWireParams(java.util.Arrays.asList(1, null, Level.LOW));
        assertEquals(3, wire.size());
        assertEquals(1, wire.get(0));
        assertNull(wire.get(1));
        assertEquals("LOW", wire.get(2));
        assertEquals(List.of(), HttpDataConverter.toWireParams(null), "null 参数列表返回空列表");
    }

    @Test
    void normalizeStringToFieldTypes() {
        assertEquals(42, HttpDataConverter.normalizeValue("42", Integer.class));
        assertEquals(42L, HttpDataConverter.normalizeValue("42", long.class));
        assertEquals(new BigDecimal("3.50"), HttpDataConverter.normalizeValue("3.50", BigDecimal.class));
        assertEquals(Boolean.TRUE, HttpDataConverter.normalizeValue("yes", Boolean.class));
        assertEquals(Boolean.FALSE, HttpDataConverter.normalizeValue("0", boolean.class));
        assertEquals("2024-01-02", HttpDataConverter.normalizeValue("2024-01-02", LocalDate.class).toString());
        assertEquals("text", HttpDataConverter.normalizeValue(7, String.class), "数字转字符串列");
    }

    @Test
    void normalizeNumbersToNarrowTypes() {
        Object asBoolean = HttpDataConverter.normalizeValue(1, Boolean.class);
        assertEquals(Boolean.TRUE, asBoolean, "数字 1 转布尔 true（MySQL tinyint 口径）");
        assertEquals(3.5f, HttpDataConverter.normalizeValue(3.5d, Float.class));
        assertEquals((short) 7, HttpDataConverter.normalizeValue(7, Short.class));
    }

    @Test
    void normalizeBytesTaggedMap() {
        byte[] raw = {9, 8, 7};
        Map<String, Object> tagged = Map.of("$bytes", Base64.getEncoder().encodeToString(raw));
        Object out = HttpDataConverter.normalizeValue(tagged, byte[].class);
        assertArrayEquals(raw, (byte[]) out, "$bytes 标记必须被还原成字节数组");
    }

    @Test
    void normalizeLeavesUnconvertibleUntouched() {
        Object original = "not-a-number";
        assertSame(original, HttpDataConverter.normalizeValue(original, Integer.class),
                "转换失败返回原值，由反射赋值阶段暴露，不能静默变成 0");
    }

    @Test
    void toEntityMapsSnakeCaseColumns() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("user_id", 9);
        row.put("name", "Alice");
        row.put("active", "1");
        row.put("amount", 1200L);
        row.put("unknown_column", "ignored");

        Row entity = HttpDataConverter.toEntity(row, Row.class);

        assertEquals(9, entity.getUserId(), "user_id 必须映射到驼峰字段 userId");
        assertEquals("Alice", entity.getName());
        assertEquals(Boolean.TRUE, entity.getActive(), "\"1\" 转布尔 true");
        assertEquals(1200L, entity.getAmount());
    }

    @Test
    void toEntitySkipsNullColumns() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", "Bob");
        row.put("user_id", null);

        Row entity = HttpDataConverter.toEntity(row, Row.class);

        assertEquals("Bob", entity.getName());
        assertNull(entity.getUserId(), "null 列不写字段，保持默认值");
    }

    @Test
    void toEntityWithEmptyRowReturnsInstance() {
        Row entity = HttpDataConverter.toEntity(Map.of(), Row.class);
        assertEquals(null, entity.getName());
        assertNull(HttpDataConverter.toEntity(null, Row.class).getName());
    }
}
