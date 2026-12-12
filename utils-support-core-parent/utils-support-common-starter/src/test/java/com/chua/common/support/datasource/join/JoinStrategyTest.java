package com.chua.common.support.datasource.join;

import com.chua.common.support.datasource.join.JoinStrategy.JoinContext;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JoinStrategy} 门户测试：inner/none 两策略真实连接语义。
 *
 * <p>门户入口 = {@code ServiceProvider.of(JoinStrategy.class).getExtension(name)}；
 * {@link JoinContext} 是策略入参载体（无 IO）。断言落在「哈希内连接行数与合并内容、
 * 一对多展开、未匹配丢弃、投影只保留存在的列、数值/字符串键同口径、null 行集合按空、
 * none 显式不支持、未知策略为 null」上。</p>
 */
class JoinStrategyTest {

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            row.put((String) keyValues[i], keyValues[i + 1]);
        }
        return row;
    }

    private static JoinStrategy strategy(String name) {
        JoinStrategy strategy = ServiceProvider.of(JoinStrategy.class).getExtension(name);
        assertNotNull(strategy, name + " 策略必须已注册");
        return strategy;
    }

    private static List<Map<String, Object>> employees() {
        return List.of(
                row("id", 1, "dept_id", 10, "name", "张三"),
                row("id", 2, "dept_id", 20, "name", "李四"),
                row("id", 3, "dept_id", 99, "name", "王五"));
    }

    private static List<Map<String, Object>> departments() {
        return List.of(
                row("dept_id", 10, "dept_name", "财务"),
                row("dept_id", 20, "dept_name", "技术"),
                row("dept_id", 20, "dept_name", "技术二部"));
    }

    @Test
    void bothStrategiesAreRegisteredWithEnabledFlags() {
        Set<String> names = ServiceProvider.of(JoinStrategy.class).getExtensions();
        assertTrue(names.contains("INNER") && names.contains("NONE"), "注册表必须含 INNER/NONE，实际 " + names);
        JoinStrategy inner = strategy("inner");
        assertEquals("inner", inner.name());
        assertTrue(inner.enabled(), "inner 必须启用");
        JoinStrategy none = strategy("none");
        assertEquals("none", none.name());
        assertFalse(none.enabled(), "none 默认不启用");
        assertNull(ServiceProvider.of(JoinStrategy.class).getExtension("outer"),
                "文档提到的 outer 尚未实现，未知策略必须返回 null 而非假策略");
    }

    @Test
    void innerJoinMatchesAndExpandsOneToMany() {
        JoinContext ctx = new JoinContext("emp", employees(), "dept", departments(), "dept_id", "dept_id", null);
        List<Map<String, Object>> joined = strategy("inner").execute(ctx);
        // 1 号员工命中财务（1 行）、2 号命中技术+技术二部（2 行）、3 号 dept 99 无匹配丢弃
        assertEquals(3, joined.size(), "内连接行数错误: " + joined);
        assertEquals("张三", joined.get(0).get("name"));
        assertEquals("财务", joined.get(0).get("dept_name"));
        assertEquals("技术", joined.get(1).get("dept_name"));
        assertEquals("技术二部", joined.get(2).get("dept_name"));
        assertEquals(2, joined.get(2).get("id"));
        assertTrue(joined.stream().noneMatch(r -> Integer.valueOf(3).equals(r.get("id"))),
                "未匹配的左行必须被丢弃（内连接语义）");
    }

    @Test
    void projectionKeepsOnlyExistingColumns() {
        JoinContext ctx = new JoinContext("emp", employees(), "dept", departments(),
                "dept_id", "dept_id", List.of("name", "dept_name", "missing_col"));
        List<Map<String, Object>> projected = strategy("inner").execute(ctx);
        assertEquals(3, projected.size());
        for (Map<String, Object> row : projected) {
            assertEquals(Set.of("name", "dept_name"), row.keySet(),
                    "投影必须只保留列出且存在的列，不存在的列静默丢弃: " + row);
        }
        // 空投影与 null 投影均输出全列
        JoinContext emptyProj = new JoinContext("emp", employees(), "dept", departments(),
                "dept_id", "dept_id", List.of());
        assertTrue(strategy("inner").execute(emptyProj).get(0).containsKey("id"),
                "空投影必须输出全列");
    }

    @Test
    void numericAndStringKeysMatchByStringValue() {
        List<Map<String, Object>> left = List.of(row("id", 1, "dept_id", 10));
        List<Map<String, Object>> right = List.of(row("dept_id", "10", "dept_name", "财务"));
        List<Map<String, Object>> joined = strategy("inner").execute(
                new JoinContext("emp", left, "dept", right, "dept_id", "dept_id", null));
        assertEquals(1, joined.size(), "数值 10 与字符串 \"10\" 必须按 String.valueOf 配对");
        assertEquals("财务", joined.get(0).get("dept_name"));
    }

    @Test
    void nullRowSetsAreTreatedAsEmpty() {
        // D16 修复后口径：JoinContext 契约承诺 null 行集合按空处理
        assertEquals(0, strategy("inner").execute(
                new JoinContext("emp", null, "dept", departments(), "dept_id", "dept_id", null)).size(),
                "左表为 null 时结果必须为空列表而非 NPE");
        assertEquals(0, strategy("inner").execute(
                new JoinContext("emp", employees(), "dept", null, "dept_id", "dept_id", null)).size(),
                "右表为 null 时结果必须为空列表而非 NPE");
        assertEquals(0, strategy("inner").execute(
                new JoinContext("emp", null, "dept", null, "dept_id", "dept_id", null)).size());
    }

    @Test
    void noneStrategyRejectsExecutionExplicitly() {
        JoinContext ctx = new JoinContext("emp", employees(), "dept", departments(), "dept_id", "dept_id", null);
        UnsupportedOperationException error = assertThrows(UnsupportedOperationException.class,
                () -> strategy("none").execute(ctx),
                "none 策略执行必须显式拒绝，不得假装单表查询成功");
        assertTrue(String.valueOf(error.getMessage()).contains("JOIN not enabled"),
                "错误信息必须给出启用口径，实际 " + error.getMessage());
    }
}
