package com.chua.common.support.base.serialize;

import com.chua.common.support.concurrent.dispatcher.provider.JacksonSerialization;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Serialization} 门户测试：jackson 实现的真实往返。
 *
 * <p>门户入口 = SPI 按名取实现（{@code jackson}，common-starter 内置）。
 * 断言落在业务结论上：注册表、name()、Bean 的 JSON 文本与往返、Map 往返、
 * 未知实现回 null（无默认回落，与 {@link com.chua.common.support.serialize.Serializer} 不同）。</p>
 *
 * <p>注：smile/fory/protobuf 实现在 filesystem/fory/protobuf starter，
 * 本类路径未装配（标未实测）。</p>
 */
class SerializationTest {

    public static class Bean implements Serializable {
        private static final long serialVersionUID = 1L;
        private String name = "chua";
        private int count = 42;
        private List<String> tags = new ArrayList<>(List.of("a", "b"));

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public int getCount() { return count; }
        public void setCount(int count) { this.count = count; }
        public List<String> getTags() { return tags; }
        public void setTags(List<String> tags) { this.tags = tags; }
    }

    @Test
    void jacksonIsRegistered() {
        Set<String> names = ServiceProvider.of(Serialization.class).getExtensions();
        assertTrue(names.contains("JACKSON"), "注册表必须含 JACKSON，实际 " + names);
        Serialization serialization = ServiceProvider.of(Serialization.class).getExtension("jackson");
        assertNotNull(serialization);
        assertEquals(JacksonSerialization.class, serialization.getClass());
        assertEquals("jackson", serialization.name());
    }

    @Test
    void unknownNameReturnsNull() {
        assertNull(ServiceProvider.of(Serialization.class).getExtension("no-such-serialization"),
                "Serialization 无默认回落，未知实现必须返回 null");
    }

    @Test
    void beanRoundTripsThroughJsonText() throws Exception {
        Serialization serialization = ServiceProvider.of(Serialization.class).getExtension("jackson");
        byte[] bytes = serialization.serialize(new Bean());
        assertEquals("{\"name\":\"chua\",\"count\":42,\"tags\":[\"a\",\"b\"]}",
                new String(bytes, StandardCharsets.UTF_8),
                "JSON 文本必须与字段逐一对应");
        Bean back = serialization.deserialize(bytes, Bean.class);
        assertEquals("chua", back.getName());
        assertEquals(42, back.getCount());
        assertEquals(List.of("a", "b"), back.getTags());
    }

    @Test
    void mapRoundTrips() throws Exception {
        Serialization serialization = ServiceProvider.of(Serialization.class).getExtension("jackson");
        TreeMap<String, String> source = new TreeMap<>(Map.of("k", "v"));
        TreeMap<?, ?> back = serialization.deserialize(serialization.serialize(source), TreeMap.class);
        assertEquals(source, back);
    }
}
