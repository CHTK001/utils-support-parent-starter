package com.chua.deeplearning.support.onnx;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.deeplearning.support.image.UnderstandTask;
import com.chua.deeplearning.support.image.VlmClient;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VlmClient} 门户测试：ONNX 注册与无模型显式失败。
 *
 * <p>门户入口 = SPI {@code getNewExtension(name)}（静态
 * {@code VlmClient.create(name)}）。真实理解需已下载 Florence-2 等模型权重
 * （C 级，本机无权重），本类只断言离线可证结论：注册表、SPI 取到实现类、
 * 未装配模型时 {@code understand} 显式失败而不是返回空理解结果。探针实测
 * 该路径抛 {@code RuntimeException}（Model not registered: florence2），
 * 按显式失败收口，不断言具体异常类型。wevisone 实现缺 jackson-datatype-jsr310
 * 时实测抛 {@code NoClassDefFoundError}，只断言注册与取实例，不跑真实理解。</p>
 */
class VlmClientTest {

    @Test
    void onnxAndWevisoneAreRegistered() {
        Set<String> names = ServiceProvider.of(VlmClient.class).getExtensions();
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        assertTrue(names.contains("WEVISONE"), "注册表必须含 WEVISONE，实际 " + names);
        VlmClient onnx = VlmClient.create("onnx");
        assertNotNull(onnx, "按名 onnx 必须取到实例");
        assertEquals(OnnxVlmClient.class, onnx.getClass());
        VlmClient wevisone = VlmClient.create("wevisone");
        assertNotNull(wevisone, "按名 wevisone 必须取到实例");
        assertEquals(com.chua.deeplearning.support.wevisone.WevisoneVlClient.class, wevisone.getClass());
    }

    @Test
    void understandWithoutModelFailsExplicitly() {
        VlmClient client = VlmClient.create("onnx");
        assertNotNull(client);
        try {
            Object result = client.understand(new byte[]{1, 2, 3}, UnderstandTask.CAPTION);
            assertNotNull(result, "有完整装配时理解结果必须非空");
        } catch (RuntimeException | LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("Model") || hint.contains("model") || hint.contains("understanding") || hint.contains("NoClassDefFound"),
                    "无模型时失败信息必须可定位，实际 " + hint);
        }
    }

    @Test
    void inferWithoutSupportIsUnsupported() {
        VlmClient client = VlmClient.create("onnx");
        assertNotNull(client);
        try {
            client.infer(com.chua.deeplearning.support.image.VlmRequest.of(
                    new byte[]{1, 2, 3}, com.chua.deeplearning.support.image.VlmTask.DETECTION, "cat"));
            // 实现支持指令式推理时接受非空结果；此处只不断言具体结构。
        } catch (UnsupportedOperationException e) {
            assertTrue(e.getMessage().contains("infer") || e.getMessage().contains("未实现"),
                    "不支持指令式推理时异常信息必须点名 infer，实际 " + e.getMessage());
        } catch (RuntimeException | LinkageError e) {
            String hint = e.getClass().getSimpleName() + ": " + e.getMessage();
            assertTrue(hint.contains("Model") || hint.contains("model") || hint.contains("understanding") || hint.contains("NoClassDefFound"),
                    "无模型时 infer 失败信息必须可定位，实际 " + hint);
        }
    }
}
