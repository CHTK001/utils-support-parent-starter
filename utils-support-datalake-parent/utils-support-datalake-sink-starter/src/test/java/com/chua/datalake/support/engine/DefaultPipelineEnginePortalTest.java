package com.chua.datalake.support.engine;

import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.model.PipelineState;
import com.chua.datalake.support.pipeline.DefaultPipelineManager;
import com.chua.datalake.support.spi.sink.AccessSink;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DefaultPipelineEngine} 门户测试。
 *
 * <p>只从对外执行入口 {@code execute(pipelineId, envelope)} 观测行为：
 * 处理段是否按 filter → parser → cleaner → standardizer 串联、
 * 过滤不过时是否丢弃并跳过 Sink、未注册的段是否 fail-closed、无段配置是否向后兼容。</p>
 *
 * <p>不使用 mock 框架：Sink 用内存实现的 {@link AccessSink} 记录投递结果，
 * 这是引擎的对外契约而不是内部协作者。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class DefaultPipelineEnginePortalTest {

    /**
     * 过滤未通过：数据被丢弃，Sink 一次都不应被调用。
     */
    @Test
    void filterDropsEnvelopeBeforeSink() {
        DefaultPipelineManager manager = new DefaultPipelineManager();
        CapturingSink sink = new CapturingSink();
        DefaultPipelineEngine engine = engine(manager, sink);

        manager.savePipeline("p1", """
                {"stages":{"default":{
                  "filter":[{"name":"field","field":"status","op":"eq","value":"PAID"}],
                  "sink":[{"type":"capture"}]
                }}}
                """);

        Map<String, Object> parsed = new HashMap<>();
        parsed.put("status", "CANCELLED");
        DataEnvelope envelope = new DataEnvelope(parsed);
        engine.execute("p1", envelope);

        assertEquals(0, sink.written.size(), "过滤未通过的数据不得进入 Sink");
        assertEquals(PipelineState.FILTERED, envelope.getState());
        assertTrue(envelope.getTrace().stream().anyMatch(line -> line.startsWith("[Stage][DROP]")),
                "丢弃必须留下可定位的痕迹，实际: " + envelope.getTrace());
    }

    /**
     * 四段串联：JSON 解析 → 去空白 → 删空值 → 字段小写 + 重命名 → 投递。
     */
    @Test
    void fullChainNormalizesDataThenWritesSink() {
        DefaultPipelineManager manager = new DefaultPipelineManager();
        CapturingSink sink = new CapturingSink();
        DefaultPipelineEngine engine = engine(manager, sink);

        manager.savePipeline("p2", """
                {"stages":{"default":{
                  "filter":[{"name":"null"}],
                  "parser":[{"name":"json"}],
                  "cleaner":[{"name":"trim"},{"name":"drop-empty"}],
                  "standardizer":[
                    {"name":"lowercase-keys"},
                    {"name":"rename","mapping":{"user_name":"userName","user_id":"userId"}}
                  ],
                  "sink":[{"type":"capture"}]
                }}}
                """);

        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("payload", "{\"USER_NAME\":\"  Tom  \",\"user_id\":7}");
        parsed.put("note", "   ");
        DataEnvelope envelope = new DataEnvelope(parsed);
        engine.execute("p2", envelope);

        assertEquals(1, sink.written.size(), "整条链路通过后必须投递一次");
        Map<String, Object> result = sink.written.get(0).getParsed();
        assertEquals("Tom", result.get("userName"), "重命名 + 去空白必须同时生效");
        assertEquals(7, result.get("userId"));
        assertFalse(result.containsKey("note"), "空值清洗必须删掉全空白字段");
        assertFalse(result.containsKey("USER_NAME"), "字段小写化后不得保留原始大小写键");
        assertEquals(PipelineState.SINK_OK, envelope.getState(), "投递成功后信封状态应为 SINK_OK");
    }

    /**
     * 声明了未注册的处理段：必须丢弃而不是跳过，否则脏数据会绕过过滤器直接落库。
     */
    @Test
    void missingProcessorFailsClosed() {
        DefaultPipelineManager manager = new DefaultPipelineManager();
        CapturingSink sink = new CapturingSink();
        DefaultPipelineEngine engine = engine(manager, sink);

        manager.savePipeline("p3", """
                {"stages":{"default":{
                  "filter":[{"name":"no-such-filter"}],
                  "sink":[{"type":"capture"}]
                }}}
                """);

        Map<String, Object> parsed = new HashMap<>();
        parsed.put("status", "PAID");
        DataEnvelope envelope = new DataEnvelope(parsed);
        engine.execute("p3", envelope);

        assertEquals(0, sink.written.size(), "缺实现时必须 fail-closed，不得放行");
        assertEquals(PipelineState.FILTERED, envelope.getState());
        assertTrue(envelope.getTrace().stream().anyMatch(line -> line.contains("未注册的处理段")),
                "必须说明丢弃原因，实际: " + envelope.getTrace());
    }

    /**
     * 完全没有处理段声明的老管线：仍然只执行 Sink，保持向后兼容。
     */
    @Test
    void pipelineWithoutStagesStillWritesSink() {
        DefaultPipelineManager manager = new DefaultPipelineManager();
        CapturingSink sink = new CapturingSink();
        DefaultPipelineEngine engine = engine(manager, sink);

        manager.savePipeline("p4", """
                {"stages":{"default":{"sink":[{"type":"capture"}]}}}
                """);

        Map<String, Object> parsed = new HashMap<>();
        parsed.put("id", 1);
        DataEnvelope envelope = new DataEnvelope(parsed);
        engine.execute("p4", envelope);

        assertEquals(1, sink.written.size());
        assertEquals(PipelineState.SINK_OK, envelope.getState());
    }

    /**
     * SPI 索引必须真的能发现内置处理段，否则 DSL 里写名字也无从解析。
     */
    @Test
    void builtinProcessorsAreDiscoverableThroughSpi() {
        DefaultPipelineManager manager = new DefaultPipelineManager();
        DefaultPipelineEngine engine = engine(manager, new CapturingSink());

        manager.savePipeline("p5", """
                {"stages":{"default":{
                  "parser":[{"name":"json"}],
                  "standardizer":[{"name":"lowercase-keys"}],
                  "sink":[{"type":"capture"}]
                }}}
                """);
        Map<String, Object> parsed = new HashMap<>();
        parsed.put("payload", "{\"A\":1}");
        DataEnvelope envelope = new DataEnvelope(parsed);
        engine.execute("p5", envelope);

        assertNotNull(envelope.getParsed().get("a"), "json 解析 + 小写化必须由 SPI 发现的内置段完成");
        assertEquals(1, envelope.getParsed().get("a"));
    }

    /**
     * 构造带内存 Sink 与自动 SPI 处理段的引擎。
     *
     * @param manager 管线管理器
     * @param sink    捕获型 Sink
     * @return 引擎实例
     */
    private DefaultPipelineEngine engine(DefaultPipelineManager manager, CapturingSink sink) {
        Map<String, com.chua.datalake.support.spi.sink.DataSink> sinks = new HashMap<>();
        sinks.put(sink.type(), sink);
        return new DefaultPipelineEngine(manager, sinks, null);
    }

    /**
     * 内存 Sink：记录每次投递的信封，按快照存副本以便断言阶段结果。
     */
    private static class CapturingSink implements AccessSink {

        private final List<DataEnvelope> written = new ArrayList<>();

        @Override
        public String type() {
            return "capture";
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public boolean write(DataEnvelope envelope, Map<String, Object> config) {
            DataEnvelope copy = new DataEnvelope(new LinkedHashMap<>(
                    envelope.getParsed() == null ? Map.of() : envelope.getParsed()));
            copy.setState(envelope.getState());
            written.add(copy);
            return true;
        }

        @Override
        public EngineDataSource<?> getDataSource() {
            return null;
        }
    }
}
