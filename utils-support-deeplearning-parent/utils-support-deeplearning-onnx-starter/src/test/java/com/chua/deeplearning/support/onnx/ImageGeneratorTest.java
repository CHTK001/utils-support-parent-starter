package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.image.ImageGenerator;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ImageGenerator} 门户测试：ONNX 注册与未指定模型显式失败。
 *
 * <p>门户入口 = 静态 {@code ImageGenerator.create(provider, apiKey)}
 * （内部走 SPI {@code getNewExtension}）。真实生成需已下载 BigGAN 等权重
 * （C 级，本机无权重时 {@code listModels()} 为空），本类只断言离线可证
 * 结论：注册表、SPI 取到实现类、未 {@code .model(...)} 指定模型时
 * {@code generate} 显式抛 {@code IllegalStateException} 而不是返回空字节。</p>
 */
class ImageGeneratorTest {

    @Test
    void onnxGeneratorIsRegistered() {
        Set<String> names = ServiceProvider.of(ImageGenerator.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        ImageGenerator generator = ImageGenerator.create("onnx", "");
        assertNotNull(generator);
        assertEquals(OnnxImageGenerator.class, generator.getClass());
    }

    @Test
    void generateWithoutModelFailsExplicitly() {
        ImageGenerator generator = ImageGenerator.create("onnx", "");
        assertNotNull(generator);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> generator.generate(1),
                "未指定模型时生成必须显式失败，不得返回空字节冒充成功");
        assertTrue(thrown.getMessage().contains("model"),
                "失败信息必须点名先指定模型，实际 " + thrown.getMessage());
    }
}
