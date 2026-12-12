package com.chua.deeplearning.support.opencv;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.engine.ModelProvider;
import com.chua.deeplearning.support.translator.TranslatorModelDefinition;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ModelProvider} 门户测试：OpenCV 模型提供者注册与原生可用性口径。
 *
 * <p>门户入口 = SPI 按名取 {@code opencv} 实现后 {@code getDefinition()}。
 * OpenCV 原生库不在本机（{@code org/opencv/core/Size} 缺失）时，
 * 取定义显式失败是契约内降级：本类断言注册表与未知实现回 {@code null}；
 * 定义读取在有原生库时断言名称/提供方非空，无原生库时断言 linkage 失败
 * 信息可读。真实模型定义字段随已装模型变化，不硬编码模型 ID。</p>
 */
class ModelProviderTest {

    @Test
    void opencvProviderIsRegistered() {
        Set<String> names = ServiceProvider.of(ModelProvider.class).getExtensions();
        assertTrue(names.contains("OPENCV"), "注册表必须含 OPENCV，实际 " + names);
        assertNull(ServiceProvider.of(ModelProvider.class).getExtension("no-such-provider"),
                "未知提供者必须返回 null");
    }

    @Test
    void definitionIsExplicitAboutNativeAvailability() {
        ModelProvider provider = ServiceProvider.of(ModelProvider.class).getExtension("opencv");
        assertNotNull(provider, "opencv 名必须能 SPI 取到实现类实例");
        try {
            TranslatorModelDefinition definition = provider.getDefinition();
            assertNotNull(definition, "有原生库时定义必须非空");
            assertNotNull(definition.getName(), "定义名称必须非空");
            assertNotNull(definition.getProvider(), "定义提供方必须非空");
        } catch (LinkageError | RuntimeException e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.toLowerCase().contains("opencv") || hint.contains("Size"),
                    "无原生库时失败信息必须可定位到 OpenCV，实际 " + hint);
        }
    }
}
