package com.chua.gson.support.json;

import com.chua.common.support.lang.json.JacksonJsonProvider;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.json.JsonProvider;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JsonProvider} 门户测试：Jackson 默认实现与 gson/fory 的 SPI 注册及门面切换。
 *
 * <p>门户入口 = {@link Json} 静态门面（SPI 默认 Jackson）与
 * {@code ServiceProvider} 按名取 gson/fory 实现；{@link Json#setImplementation}
 * 运行时切换在测后还原。断言落在业务结论上：注册表、门面默认实现、序列化文本、
 * 反序列化往返、校验、空实现切换拒绝（null 不得顶替当前实现）。</p>
 *
 * <p>注：fastjson 实现的真实序列化在 fastjson-starter 模块（SPI 名 fastjson），
 * 本类路径不装配时其注册由 SPI 目录断言覆盖、序列化标未实测。</p>
 */
class JsonProviderTest {

    private JsonProvider original;

    @AfterEach
    void restore() {
        if (original != null) {
            Json.setImplementation(original);
        }
    }

    public static class Bean {
        public String name = "demo";
        public int count = 7;
    }

    @Test
    void jacksonIsDefaultAndGsonForyRegistered() {
        Set<String> names = ServiceProvider.of(JsonProvider.class).getExtensions();
        assertTrue(names.contains("JACKSON"), "注册表必须含 JACKSON，实际 " + names);
        assertTrue(names.contains("GSON"), "注册表必须含 GSON，实际 " + names);
        assertTrue(names.contains("FORY"), "注册表必须含 FORY，实际 " + names);
        original = Json.getImplementation();
        assertEquals(JacksonJsonProvider.class, original.getClass(),
                "Json 门面默认实现必须是 JacksonJsonProvider（@SpiDefault）");
        JsonProvider fallback = ServiceProvider.of(JsonProvider.class).getExtension("no-such-json");
        assertEquals(JacksonJsonProvider.class, fallback.getClass(),
                "JacksonJsonProvider 标 @SpiDefault，未知实现必须回落默认实现而非 null");
    }

    @Test
    void jacksonRoundTripsThroughFacade() {
        original = Json.getImplementation();
        assertEquals("{\"k\":\"v\"}", Json.toJson(Map.of("k", "v")));
        assertTrue(Json.validate("{\"a\":1}"));
        assertEquals(false, Json.validate("not-json"));
        assertEquals(1, Json.fromJson("{\"a\":1}", Map.class).get("a"));
        Bean bean = Json.fromJson("{\"name\":\"x\",\"count\":3}", Bean.class);
        assertEquals("x", bean.name);
        assertEquals(3, bean.count);
    }

    @Test
    void gsonImplementationIsUsableViaSpi() {
        JsonProvider gson = ServiceProvider.of(JsonProvider.class).getExtension("gson");
        assertNotNull(gson);
        assertEquals(GsonJsonProvider.class, gson.getClass());
        assertEquals("{\"k\":\"v\"}", gson.toJson(Map.of("k", "v")));
        assertEquals("v", gson.fromJson("{\"k\":\"v\"}", Map.class).get("k"));
    }

    @Test
    void foryImplementationSerializes() {
        JsonProvider fory = ServiceProvider.of(JsonProvider.class).getExtension("fory");
        assertNotNull(fory);
        assertEquals("{\"k\":\"v\"}", fory.toJson(Map.of("k", "v")));
    }

    @Test
    void nullImplementationIsRejected() {
        original = Json.getImplementation();
        assertThrows(IllegalArgumentException.class, () -> Json.setImplementation(null),
                "null 实现必须显式拒绝，不得把当前实现顶成空");
        assertEquals(JacksonJsonProvider.class, Json.getImplementation().getClass(),
                "拒绝后当前实现必须保持不变");
    }
}
