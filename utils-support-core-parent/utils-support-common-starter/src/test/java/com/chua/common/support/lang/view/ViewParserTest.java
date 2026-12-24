package com.chua.common.support.lang.view;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ViewParser} 门户测试：覆盖 SPI 注册的全部 9 个视图还原器。
 *
 * <p>门户口径：生产消费方（SSH shell 的 {@code ShellMethodServerHandler}）只做三件事——
 * 按显式格式名取实现、遍历 {@link ViewParser#support(Object)} 命中者、
 * 按 {@link ViewParser#getOrder()} 升序取第一个；因此本测试断言
 * 「同一套选择规则 + 渲染结果」而不是各实现类的内部格式细节。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class ViewParserTest {

    /**
     * 扁平字符串列表。
     *
     * @return 数据
     */
    private static List<String> stringList() {
        return new ArrayList<>(List.of("alpha", "beta"));
    }

    /**
     * 两行两列的表格数据。
     *
     * @return 数据
     */
    private static List<Map<String, Object>> rows() {
        List<Map<String, Object>> rows = new ArrayList<>();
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
     * 键值数据。
     *
     * @return 数据
     */
    private static Map<String, Object> keyValues() {
        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("host", "10.0.0.1");
        kv.put("port", 8080);
        return kv;
    }

    /**
     * 图表数据（数值键值）。
     *
     * @return 数据
     */
    private static Map<String, Object> chart() {
        Map<String, Object> chart = new LinkedHashMap<>();
        chart.put("cpu", 3);
        chart.put("mem", 7);
        return chart;
    }

    /**
     * 注册表：9 个实现全部可实例化，顺序值合法，格式名与 SPI 键一致。
     */
    @Test
    void registryExposesAllViewParsers() {
        Map<String, ViewParser> all = ServiceProvider.of(ViewParser.class).list();
        assertEquals(9, all.size(), "应注册 9 个视图还原器，实际 " + all.keySet());
        assertFalse(all.containsValue(null), "list() 不得包含 null");

        for (String expected : new String[]{"TABLE", "PLAIN", "LIST", "KV", "CARD", "TREE",
                "MD", "BARCHART", "JSON"}) {
            assertNotNull(all.get(expected), "缺少格式 " + expected + "，实际 " + all.keySet());
        }

        for (Map.Entry<String, ViewParser> entry : all.entrySet()) {
            assertTrue(entry.getValue().getOrder() >= 0,
                    "顺序值不得为负: " + entry.getKey());
        }
        // 表格/纯文本/列表是最通用的一档，顺序必须最小，否则自动选择会落到别的格式
        assertTrue(all.get("TABLE").getOrder() < all.get("JSON").getOrder(),
                "TABLE 应优先于 JSON 兜底");
        assertEquals(Integer.MAX_VALUE, all.get("JSON").getOrder(), "JSON 必须是最后兜底");
    }

    /**
     * 各格式在真实数据上的渲染：必须出现该格式的特征与原始数据。
     */
    @Test
    void eachParserRendersItsOwnShape() {
        Map<String, ViewParser> all = ServiceProvider.of(ViewParser.class).list();

        String list = all.get("LIST").render(stringList());
        assertTrue(list.contains("alpha") && list.contains("beta"), "LIST 必须列出全部元素: " + list);

        String table = all.get("TABLE").render(rows());
        assertTrue(table.contains("id") && table.contains("name"), "TABLE 必须有表头: " + table);
        assertTrue(table.contains("张三") && table.contains("李四"), "TABLE 必须有数据行: " + table);

        String plain = all.get("PLAIN").render(rows());
        assertTrue(plain.contains("id") && plain.contains("张三"), "PLAIN 必须含表头与数据: " + plain);
        assertFalse(plain.contains("|"), "PLAIN 不得使用 markdown 分隔符: " + plain);

        String md = all.get("MD").render(rows());
        assertTrue(md.contains("|"), "MD 必须用竖线表格: " + md);

        String kv = all.get("KV").render(keyValues());
        assertTrue(kv.contains("host") && kv.contains("10.0.0.1"), "KV 必须含键值: " + kv);

        String card = all.get("CARD").render(keyValues());
        assertTrue(card.contains("host") && card.contains("10.0.0.1"), "CARD 必须含键值: " + card);

        String json = all.get("JSON").render(keyValues());
        assertTrue(json.contains("\"host\""), "JSON 必须是带引号的 JSON 文本: " + json);
        assertTrue(json.contains("10.0.0.1"), "JSON 必须保留值: " + json);

        String chart = all.get("BARCHART").render(chart());
        assertTrue(chart.contains("cpu") && chart.contains("mem"), "BARCHART 必须标注分类: " + chart);
    }

    /**
     * 自动选择规则：消费方按 support() 命中 + getOrder() 升序取第一个。
     *
     * <p>列表/表格数据应落到 TABLE（顺序最小）；任意字符串与标量应落到 JSON 兜底。</p>
     */
    @Test
    void selectionFollowsSupportThenOrder() {
        Map<String, ViewParser> all = ServiceProvider.of(ViewParser.class).list();

        assertEquals("TableViewParser", select(all, stringList()).getClass().getSimpleName(),
                "列表数据应由 TABLE 承接");
        assertEquals("TableViewParser", select(all, rows()).getClass().getSimpleName(),
                "表格数据应由 TABLE 承接");
        assertEquals("TableViewParser", select(all, keyValues()).getClass().getSimpleName(),
                "Map 数据应由 TABLE 承接（顺序最小）");

        for (Object scalar : new Object[]{"| a | b |", "a\tb", "{\"x\":1}", 42}) {
            assertEquals("JsonViewParser", select(all, scalar).getClass().getSimpleName(),
                    "非常规数据必须由 JSON 兜底，实际: " + scalar);
        }
    }

    /**
     * null 输入的兜底契约：只有 JSON 兜底把 null 视作受支持并由其余实现拒绝；
     * 各实现 render(null) 必须输出约定占位符（JSON {@code "(null)"}，其余 {@code "(empty)"}），
     * 且任意样本都能经 support + order 选路落到确定的实现。
     *
     * <p>消费方是「遍历全部实现找第一个 support=true」，任一实现抛异常会中断整条选择链。</p>
     */
    @Test
    void nullRendersContractPlaceholderAndSamplesSelectExpectedParser() {
        Map<String, ViewParser> all = ServiceProvider.of(ViewParser.class).list();
        List<Object> samples = new ArrayList<>();
        samples.add(null);
        samples.add(stringList());
        samples.add(rows());
        samples.add(keyValues());
        samples.add(chart());
        samples.add("plain text");
        samples.add(42);
        samples.add(new byte[]{1, 2, 3});

        for (Map.Entry<String, ViewParser> entry : all.entrySet()) {
            boolean json = "JSON".equals(entry.getKey());
            assertEquals(json, entry.getValue().support(null),
                    entry.getKey() + " 对 null 的 support 口径");
            assertEquals(json ? "(null)" : "(empty)", entry.getValue().render(null),
                    entry.getKey() + " render(null) 占位符");
        }
        for (Object sample : samples) {
            String expected = sample instanceof Iterable || sample instanceof Map || sample instanceof byte[]
                    ? "TableViewParser" : "JsonViewParser";
            assertEquals(expected, select(all, sample).getClass().getSimpleName(),
                    "样本应落到确定的视图实现: " + sample);
        }
    }

    /**
     * 按消费方规则选择一个实现。
     *
     * @param all  全部实现
     * @param data 数据
     * @return 命中的顺序最小实现
     */
    private static ViewParser select(Map<String, ViewParser> all, Object data) {
        return all.values().stream()
                .filter(parser -> parser.support(data))
                .min((a, b) -> Integer.compare(a.getOrder(), b.getOrder()))
                .orElseThrow(() -> new AssertionError("没有任何实现支持该数据: " + data));
    }
}
