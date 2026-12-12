package com.chua.common.support.serialize;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Serializer} 门户测试：java（@SpiDefault）与 json（带参）两实现。
 *
 * <p>门户入口 = SPI 按名取实现：{@code java} 无参可取且为默认回落；
 * {@code json} 需目标类型构造参数，SPI 无参取命中默认回落（带参口径），
 * 真实 JSON 往返经 {@link SerializerFlow} 的类型安全入口与 {@link JsonSerializer}
 * 带参构造验证。断言落在业务结论上：注册表、默认回落、类型化 JSON 文本与往返、
 * Java 原生往返、空输入归一 null、Flow 默认 JSON 与 use 切换。</p>
 *
 * <p>注：kryo/fory/protobuf 实现在各自 starter，本类路径未装配（标未实测）；
 * SPI 未知名命中 @SpiDefault 的 JavaSerializer 是既定回落语义，不是静默吞错。</p>
 */
class SerializerTest {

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
    void javaAndJsonAreRegistered() {
        Set<String> names = ServiceProvider.of(Serializer.class).getExtensions();
        assertTrue(names.contains("JAVA"), "注册表必须含 JAVA，实际 " + names);
        assertTrue(names.contains("JSON"), "注册表必须含 JSON，实际 " + names);
        Serializer<Bean> java = ServiceProvider.of(Serializer.class).getExtension("java");
        assertNotNull(java);
        assertEquals(JavaSerializer.class, java.getClass());
    }

    @Test
    void unknownNameFallsBackToJavaDefault() {
        Serializer<Bean> fallback = ServiceProvider.of(Serializer.class).getExtension("no-such-serializer");
        assertNotNull(fallback, "@SpiDefault 回落必须给出 JavaSerializer 而非 null");
        assertEquals(JavaSerializer.class, fallback.getClass());
        Bean bean = new Bean();
        assertEquals("chua", fallback.deserialize(fallback.serialize(bean)).getName(),
                "回落实现必须真实往返");
    }

    @Test
    void jsonRequiresTypeArgAndRoundTrips() {
        // json 实现需要目标类型构造参数：SPI 无参取命中默认回落（带参口径）
        Serializer<Bean> raw = ServiceProvider.of(Serializer.class).getExtension("json");
        assertEquals(JavaSerializer.class, raw.getClass(),
                "带参实现无参取必须回落默认实现，不得静默造一个无类型 JsonSerializer");
        Serializer<Bean> carried = ServiceProvider.of(Serializer.class).getNewExtension("json", Bean.class);
        assertEquals(JsonSerializer.class, carried.getClass(), "带类型参数必须取到 JsonSerializer");
        byte[] bytes = carried.serialize(new Bean());
        String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("{\"name\":\"chua\",\"count\":42,\"tags\":[\"a\",\"b\"]}", text,
                "JSON 文本必须与类型字段逐一对应");
        Bean back = carried.deserialize(bytes);
        assertEquals("chua", back.getName());
        assertEquals(42, back.getCount());
        assertEquals(List.of("a", "b"), back.getTags());
    }

    @Test
    void javaNativeRoundTripsAndEmptyIsNull() {
        Serializer<Bean> java = ServiceProvider.of(Serializer.class).getExtension("java");
        byte[] bytes = java.serialize(new Bean());
        assertTrue(bytes.length > 0, "Java 序列化必须产出字节");
        Bean back = java.deserialize(bytes);
        assertEquals("chua", back.getName());
        assertEquals(42, back.getCount());
        assertEquals(List.of("a", "b"), back.getTags());
        assertNull(java.deserialize(null), "空输入必须归一 null");
        assertNull(java.deserialize(new byte[0]), "零长输入必须归一 null");
    }

    @Test
    void flowDefaultsToJsonAndSwitchesSerializer() {
        SerializerFlow flow = new SerializerFlow();
        assertEquals(JsonSerializer.class, flow.getSerializer().getClass(),
                "Flow 默认序列化器必须是 JsonSerializer");
        byte[] bytes = flow.serialize(new Bean());
        Bean back = flow.deserialize(bytes, Bean.class);
        assertEquals("chua", back.getName());
        assertEquals(42, back.getCount());

        SerializerFlow javaFlow = flow.use(new JavaSerializer<>());
        assertEquals(JavaSerializer.class, javaFlow.getSerializer().getClass());
        Bean javaBack = javaFlow.deserialize(javaFlow.serialize(new Bean()));
        assertEquals("chua", javaBack.getName());
        assertNull(flow.deserialize(null, Bean.class), "Flow 空输入必须归一 null");
    }
}
