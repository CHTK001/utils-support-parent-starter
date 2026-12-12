package com.chua.deeplearning.support.onnx.moderation;

import com.chua.common.support.ai.moderation.ModerationClient;
import com.chua.common.support.ai.moderation.ModerationResult;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link OnnxModerationClient} 门户测试：SPI 注册、无模型显式失败与图片不支持口径。
 *
 * <p>门户入口 = {@link ModerationClient#create(String, String)}（SPI 按名 toxic-bert/onnx 双别名）。
 * 真实文本审核需 toxic-bert 权重（本模块测试类路径无权重资源），未注册模型时实现必须
 * 显式抛 {@link IllegalStateException} 点明模型未注册；图片审核走接口默认方法直接抛
 * {@link UnsupportedOperationException}（契约要求「不得静默返回通过」）。
 * 断言落在业务结论上：注册表、双别名同一实现、无模型文本审核显式失败、图片审核显式不支持、
 * 结果记录的字段归一与越界收敛。</p>
 */
class OnnxModerationClientTest {

    @Test
    void toxicBertAndOnnxAliasesAreRegistered() {
        Set<String> names = ServiceProvider.of(ModerationClient.class).getExtensions();
        assertTrue(names.contains("TOXIC-BERT"), "注册表必须含 TOXIC-BERT，实际 " + names);
        assertTrue(names.contains("ONNX"), "注册表必须含 ONNX，实际 " + names);
        ModerationClient byToxic = ModerationClient.create("toxic-bert", "toxic-bert");
        ModerationClient byOnnx = ModerationClient.create("onnx", "toxic-bert");
        assertNotNull(byToxic);
        assertNotNull(byOnnx);
        assertEquals(OnnxModerationClient.class, byToxic.getClass());
        assertEquals(byToxic.getClass(), byOnnx.getClass(), "toxic-bert/onnx 必须是同一实现类的双别名");
        assertNull(ServiceProvider.of(ModerationClient.class).getExtension("no-such-moderation"),
                "未知实现必须返回 null");
        byToxic.close();
        byOnnx.close();
    }

    @Test
    void unregisteredModelFailsExplicitlyOnText() {
        Assumptions.assumeTrue(
                ServiceProvider.of(ModerationClient.class).getExtensions().contains("TOXIC-BERT"),
                "onnx-starter 未装配时本类跳过并标未实测");
        ModerationClient client = ModerationClient.create("toxic-bert", "toxic-bert");
        try {
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> client.moderate("hello world"),
                    "无模型权重时文本审核必须显式失败，不得静默判通过");
            assertTrue(ex.getMessage() != null && !ex.getMessage().isBlank(),
                    "失败信息必须可读（点名未注册模型或原生库不可用），实际 " + ex.getMessage());
        } finally {
            client.close();
        }
    }

    @Test
    void imageModerationIsExplicitlyUnsupported() {
        ModerationClient client = ModerationClient.create("toxic-bert", "toxic-bert");
        try {
            assertThrows(UnsupportedOperationException.class,
                    () -> client.moderateImage(new byte[]{1, 2, 3}),
                    "图片审核不支持时必须显式抛错，契约禁止静默返回「通过」");
        } finally {
            client.close();
        }
    }

    @Test
    void resultRecordClampsScores() {
        ModerationResult result = new ModerationResult(false, Map.of("toxic", 1.7, "clean", -0.2), 9.9, "m");
        assertEquals(1.0, result.categories().get("toxic"), "超 1 得分必须收敛到 1");
        assertEquals(0.0, result.categories().get("clean"), "负得分必须收敛到 0");
        assertEquals(1.0, result.maxScore(), "maxScore 超界必须收敛到 1");
        assertFalse(result.flagged());
        ModerationResult empty = new ModerationResult(false, null, Double.NaN, null);
        assertTrue(empty.categories().isEmpty(), "null 分类必须归一为空表");
        assertEquals(0.0, empty.maxScore(), "NaN maxScore 必须归一为 0");
    }
}
