package com.chua.nitrite.support.sink;

import com.chua.datalake.support.model.DataEnvelope;
import org.dizitart.no2.Nitrite;
import org.dizitart.no2.collection.NitriteCollection;
import org.dizitart.no2.mvstore.MVStoreModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NitriteSink} 门户测试：用**真实临时目录的 Nitrite 文件库**验证写入落盘。
 *
 * <p>Nitrite 是嵌入式库，不需要外部服务，因此这里跑的是真实链路（不是替身）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class NitriteSinkTest {

    /**
     * 正常写入：写进文件库后，重新打开同一文件能查到该文档。
     */
    @Test
    void writePersistsDocument(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("datalake.db");
        NitriteSink sink = new NitriteSink().withFile(file.toString(), "logs");

        DataEnvelope envelope = new DataEnvelope(new LinkedHashMap<>(Map.of(
                "level", "ERROR", "count", 3, "payload", Map.of("k", "v"))));
        envelope.setPipelineId("logs");
        envelope.setTraceId("t1");
        assertTrue(sink.write(envelope, Map.of()), "写入必须成功");
        // 关闭后重新打开同一文件（同一文件不能同时被两个实例打开）
        sink.stop();

        Nitrite nitrite = Nitrite.builder()
                .loadModule(MVStoreModule.withConfig().filePath(file.toString()).build())
                .openOrCreate();
        try {
            NitriteCollection collection = nitrite.getCollection("logs");
            assertEquals(1L, collection.size(), "文档必须落盘，实际 " + collection.size());
            var document = collection.find().firstOrNull();
            assertEquals("ERROR", document.get("level"));
            assertEquals(3L, ((Number) document.get("count")).longValue());
        } finally {
            nitrite.close();
        }
    }

    /**
     * 集合名回落：未配置时用 pipelineId，再缺省默认集合。
     */
    @Test
    void collectionFallsBackToPipelineId(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("fallback.db");
        NitriteSink sink = new NitriteSink().withFile(file.toString(), null);
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setPipelineId("pipe-x");
        assertTrue(sink.write(envelope, Map.of()));
        sink.stop();

        Nitrite nitrite = Nitrite.builder()
                .loadModule(MVStoreModule.withConfig().filePath(file.toString()).build())
                .openOrCreate();
        try {
            assertEquals(1L, nitrite.getCollection("pipe-x").size(), "必须落到 pipelineId 命名的集合");
        } finally {
            nitrite.close();
        }
    }

    /**
     * 空数据与未配置路径：返回 false，不落到进程当前目录。
     */
    @Test
    void emptyDataAndMissingPathReturnFalse() {
        NitriteSink sink = new NitriteSink();
        assertFalse(sink.write(null, Map.of()), "空信封必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of()), Map.of()), "空业务数据必须返回 false");
        assertFalse(sink.write(new DataEnvelope(Map.of("a", 1)), Map.of()), "未配置 path 必须返回 false");
        assertNull(sink.getDataSource(), "访问型 Sink 不暴露数据源");
        assertEquals("nitrite", sink.type());
    }

    /**
     * config 覆盖集合名。
     */
    @Test
    void configOverridesCollection(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("cfg.db");
        NitriteSink sink = new NitriteSink().withFile(file.toString(), "instance");
        DataEnvelope envelope = new DataEnvelope(Map.of("a", 1));
        envelope.setPipelineId("p");
        assertTrue(sink.write(envelope, Map.of("collection", "cfg")));
        sink.stop();

        Nitrite nitrite = Nitrite.builder()
                .loadModule(MVStoreModule.withConfig().filePath(file.toString()).build())
                .openOrCreate();
        try {
            assertEquals(1L, nitrite.getCollection("cfg").size(), "config.collection 必须优先");
            assertEquals(0L, nitrite.getCollection("instance").size());
        } finally {
            nitrite.close();
        }
    }

    /**
     * SPI 索引可达性。
     */
    @Test
    void spiIndexRegistersNitriteSink() throws Exception {
        try (var in = NitriteSink.class.getClassLoader()
                .getResourceAsStream("META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink")) {
            assertTrue(in != null, "SPI 索引缺失：nitrite sink 将静默不可发现");
            String content = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(content.contains("nitrite=com.chua.nitrite.support.sink.NitriteSink"),
                    "SPI 索引必须登记 nitrite 别名");
        }
    }
}