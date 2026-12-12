package com.chua.datalake.support.stage;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link StageProcessor} 门户测试：七个内置处理段经 SPI 按名发现并真实执行。
 *
 * <p>门户入口 = {@code ServiceProvider.of(StageProcessor.class).getExtension(别名)}，
 * 别名带短横线（{@code filter-null} 等；冒号会被当描述类型分隔符，{@code filter:null} 取不到）。
 * 断言落在业务结论上：注册目录、stage/type 口径、过滤丢弃语义（含 null 段的
 * 「全部为空才丢弃」）、JSON 解析、trim/drop-empty 清洗、lowercase/rename 标准化。</p>
 *
 * <p>注：管线级串联（四段顺序、fail-closed、决策段）由
 * {@code DefaultPipelineEnginePortalTest} 在引擎门户覆盖，本类只补处理段目录与单段语义。</p>
 */
class StageProcessorTest {

    private static StageProcessor processor(String alias) {
        StageProcessor processor = ServiceProvider.of(StageProcessor.class).getExtension(alias);
        assertNotNull(processor, "别名 " + alias + " 必须能 SPI 取到实现");
        return processor;
    }

    @Test
    void builtinStagesAreDiscoverable() {
        Set<String> names = ServiceProvider.of(StageProcessor.class).getExtensions();
        for (String name : new String[]{"FILTER-NULL", "FILTER-FIELD", "PARSER-JSON",
                "CLEANER-TRIM", "CLEANER-DROP-EMPTY", "STANDARDIZER-RENAME",
                "STANDARDIZER-LOWERCASE-KEYS"}) {
            assertTrue(names.contains(name), "注册表必须含 " + name + "，实际 " + names);
        }
        // 冒号是 SPI 名称的描述类型分隔符，历史坑：别名统一用短横线
        assertNull(ServiceProvider.of(StageProcessor.class).getExtension("filter:null"),
                "冒号别名必须取不到（设计口径，DSL 用短横线）");
        assertNull(ServiceProvider.of(StageProcessor.class).getExtension("no-such-stage"),
                "未知实现必须返回 null");
        assertEquals("filter", processor("filter-null").stage());
        assertEquals("null", processor("filter-null").type());
        assertEquals("parser", processor("parser-json").stage());
        assertEquals("json", processor("parser-json").type());
        assertEquals("cleaner", processor("cleaner-trim").stage());
        assertEquals("standardizer", processor("standardizer-rename").stage());
    }

    @Test
    void nullFilterDropsOnlyWhenAllValuesEmpty() {
        StageProcessor nullFilter = processor("filter-null");
        Map<String, Object> mixed = new LinkedHashMap<>();
        mixed.put("a", null);
        mixed.put("b", 1);
        assertTrue(nullFilter.process(new DataEnvelope(new HashMap<>(mixed)), Map.of()),
                "存在非空值时必须放行，单个 null 字段不是丢弃理由");
        assertTrue(nullFilter.process(new DataEnvelope(new HashMap<>(mixed)), Map.of("allEmpty", true)),
                "allEmpty=true 时仍有非空值 b，放行");
        Map<String, Object> allEmpty = new LinkedHashMap<>();
        allEmpty.put("a", null);
        allEmpty.put("b", "  ");
        assertFalse(nullFilter.process(new DataEnvelope(new HashMap<>(allEmpty)), Map.of()),
                "全空必须丢弃");
        assertFalse(nullFilter.process(new DataEnvelope(new HashMap<>(allEmpty)), Map.of("allEmpty", true)),
                "allEmpty=true 且全空必须丢弃");
        assertFalse(nullFilter.process(new DataEnvelope(new LinkedHashMap<>()), Map.of()),
                "空 parsed 必须丢弃");
    }

    @Test
    void fieldFilterComparesByOpAndLeavesTrace() {
        StageProcessor field = processor("filter-field");
        Map<String, Object> eq = Map.of("field", "status", "op", "eq", "value", "PAID");
        assertTrue(field.process(new DataEnvelope(new HashMap<>(Map.of("status", "PAID"))), eq),
                "PAID 必须通过 eq 过滤");
        DataEnvelope rejected = new DataEnvelope(new HashMap<>(Map.of("status", "CANCELLED")));
        assertFalse(field.process(rejected, eq), "CANCELLED 不得通过 eq=PAID");
        assertTrue(rejected.getTrace().stream().anyMatch(line -> line.contains("丢弃")),
                "丢弃必须留下可定位痕迹，实际 " + rejected.getTrace());
        assertTrue(field.process(new DataEnvelope(new HashMap<>(Map.of("status", "x"))),
                Map.of("op", "eq")), "未配置 field 时放行并留痕，不得静默丢弃");
    }

    @Test
    void jsonParserMergesObjectFields() {
        StageProcessor json = processor("parser-json");
        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of("payload", "{\"A\":1,\"b\":\"x\"}")));
        assertTrue(json.process(envelope, Map.of()));
        assertEquals(1, envelope.getParsed().get("A"));
        assertEquals("x", envelope.getParsed().get("b"));
        assertEquals("{\"A\":1,\"b\":\"x\"}", envelope.getParsed().get("payload"),
                "原 payload 字段必须保留");
    }

    @Test
    void trimThenDropEmptyCleansValues() {
        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("name", "  Tom  ");
        parsed.put("note", "   ");
        DataEnvelope envelope = new DataEnvelope(parsed);
        assertTrue(processor("cleaner-trim").process(envelope, Map.of()));
        assertEquals("Tom", envelope.getParsed().get("name"), "trim 必须去掉首尾空白");
        assertEquals("", envelope.getParsed().get("note"));
        assertTrue(processor("cleaner-drop-empty").process(envelope, Map.of()));
        assertFalse(envelope.getParsed().containsKey("note"), "drop-empty 必须删掉已 trim 为空的字段");
        assertEquals("Tom", envelope.getParsed().get("name"));
    }

    @Test
    void lowercaseThenRenameNormalizesKeys() {
        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of("USER_NAME", "Tom", "USER_ID", 7)));
        assertTrue(processor("standardizer-lowercase-keys").process(envelope, Map.of()));
        assertTrue(envelope.getParsed().containsKey("user_name"), "小写化后必须有 user_name");
        assertFalse(envelope.getParsed().containsKey("USER_NAME"), "不得保留大写键");
        assertTrue(processor("standardizer-rename").process(envelope,
                Map.of("mapping", Map.of("user_name", "userName", "user_id", "userId"))));
        assertEquals("Tom", envelope.getParsed().get("userName"));
        assertEquals(7, envelope.getParsed().get("userId"));
        assertFalse(envelope.getParsed().containsKey("user_name"), "重命名后旧键必须消失");
    }
}
