package com.chua.datalake.support.stage;

import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.ai.AiStageClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
 * {@link StageProcessor} 门户测试：七个内置处理段 + 四个 AI 处理段经 SPI 按名发现并真实执行。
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

    /**
     * 每个用例前清空 AI 客户端绑定，避免用例间互相影响。
     */
    @BeforeEach
    void clearAiClientsBefore() {
        AiStageClients.unbind();
    }

    /**
     * 用例结束后同样清空，避免残留绑定影响其它测试类。
     */
    @AfterEach
    void clearAiClientsAfter() {
        AiStageClients.unbind();
    }

    /**
     * 构造一个只回固定答案的对话客户端替身（模型是外部不可控依赖，允许替换）。
     *
     * @param answer 固定答案
     * @return 客户端
     */
    private static ChatClient stubClient(String answer) {
        return new ChatClient() {
            @Override
            public String chatSync(String prompt) {
                return answer;
            }

            @Override
            public void close() {
            }
        };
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

    @Test
    void aiStagesAreDiscoverableAndUnavailableWithoutClient() {
        Set<String> names = ServiceProvider.of(StageProcessor.class).getExtensions();
        for (String name : new String[]{"FILTER-AI", "PARSER-AI", "CLEANER-AI", "STANDARDIZER-AI"}) {
            assertTrue(names.contains(name), "注册表必须含 " + name + "，实际 " + names);
        }
        assertEquals("ai", processor("filter-ai").type());
        assertEquals("filter", processor("filter-ai").stage());
        assertFalse(processor("filter-ai").available(),
                "未绑定 ChatClient 时 AI 段必须自报不可用（/stages 据此展示 available=false）");
        AiStageClients.bind(stubClient("YES"));
        assertTrue(processor("filter-ai").available(), "绑定后必须自报可用");
    }

    @Test
    void aiFilterJudgesByModelAnswer() {
        StageProcessor filter = processor("filter-ai");
        AiStageClients.bind(stubClient("YES"));
        DataEnvelope kept = new DataEnvelope(new HashMap<>(Map.of("orderId", "A1")));
        assertTrue(filter.process(kept, Map.of()), "YES 必须放行");

        AiStageClients.bind(stubClient("NO"));
        DataEnvelope dropped = new DataEnvelope(new HashMap<>(Map.of("orderId", "A2")));
        assertFalse(filter.process(dropped, Map.of()), "NO 必须丢弃");
        assertTrue(dropped.getTrace().stream().anyMatch(line -> line.contains("丢弃")),
                "丢弃必须留痕，实际 " + dropped.getTrace());

        AiStageClients.bind(stubClient("maybe later"));
        DataEnvelope unparsed = new DataEnvelope(new HashMap<>(Map.of("orderId", "A3")));
        assertFalse(filter.process(unparsed, Map.of()), "答案无法判定时必须 fail-closed 丢弃");
        assertTrue(unparsed.getTrace().stream().anyMatch(line -> line.contains("无法判定")),
                "无法判定必须写明原因，实际 " + unparsed.getTrace());
    }

    @Test
    void aiParserMergesModelJsonAndKeepsSourceFields() {
        StageProcessor parser = processor("parser-ai");
        AiStageClients.bind(stubClient("```json\n{\"orderId\":\"A1\",\"amount\":12}\n```"));
        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of("payload", "A1|12")));
        assertTrue(parser.process(envelope, Map.of()), "合法 JSON 对象必须通过");
        assertEquals("A1", envelope.getParsed().get("orderId"), "模型字段必须并入");
        assertEquals(12, envelope.getParsed().get("amount"));
        assertEquals("A1|12", envelope.getParsed().get("payload"), "merge=true 时原字段必须保留");

        AiStageClients.bind(stubClient("{\"orderId\":\"A2\"}"));
        DataEnvelope replaced = new DataEnvelope(new LinkedHashMap<>(Map.of("payload", "A2")));
        assertTrue(parser.process(replaced, Map.of("merge", false)), "merge=false 必须整体替换");
        assertFalse(replaced.getParsed().containsKey("payload"), "替换模式不得保留原字段");
    }

    @Test
    void aiStageFailsClosedWithoutClientOrBadAnswer() {
        DataEnvelope noClient = new DataEnvelope(new HashMap<>(Map.of("orderId", "A1")));
        assertFalse(processor("standardizer-ai").process(noClient, Map.of()),
                "没有 ChatClient 时 AI 段必须丢弃而不是静默放行");
        assertTrue(noClient.getTrace().stream().anyMatch(line -> line.contains("ChatClient")),
                "缺客户端必须写明原因，实际 " + noClient.getTrace());

        AiStageClients.bind(stubClient("抱歉，我无法处理"));
        DataEnvelope badAnswer = new DataEnvelope(new HashMap<>(Map.of("orderId", "A1")));
        assertFalse(processor("cleaner-ai").process(badAnswer, Map.of()),
                "模型未返回 JSON 时必须丢弃");
        assertTrue(badAnswer.getTrace().stream().anyMatch(line -> line.contains("JSON")),
                "解析失败必须留痕，实际 " + badAnswer.getTrace());
    }
}
