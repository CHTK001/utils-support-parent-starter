package com.chua.common.support.ai.portal;

import com.chua.common.support.ai.audio.AudioClientSetting;
import com.chua.common.support.ai.audio.TextToAudioClientSetting;
import com.chua.common.support.ai.chat.DecisionsSetting;
import com.chua.common.support.ai.chat.ModelDefinition;
import com.chua.common.support.ai.embedding.EmbeddingClientSetting;
import com.chua.common.support.ai.feature.FeatureClientSetting;
import com.chua.common.support.ai.translate.TranslateClientSetting;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Assumptions;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 类 SPI 门户测试的公共支撑。
 *
 * <p>只放「多个门户共用」的东西：配置构造、能力声明校验、实现模块在场判定。
 * 不在这里放任何产品逻辑的替身，也不 mock 上游。</p>
 *
 * <p><b>运行前提</b>：本包测试断言的是「装配完整 AI 实现模块后」的门户注册表。
 * 只用 {@code mvn test -pl utils-support-common-starter} 单模块运行时，实现 jar 不在
 * 运行时 classpath，此时 {@link #requireImplementation} 会跳过用例并明确说明原因；
 * 门户验收必须由完整 classpath 的启动器执行（见交付说明）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class AiPortalTestSupport {

    /**
     * 一个确定不可达的本机端点：连接会被立即拒绝，用于验证「远端不可用必须显式失败」。
     * 不依赖外网，也不 mock 产品逻辑。
     */
    static final String DEAD_ENDPOINT = "http://127.0.0.1:1";

    /**
     * 判定某个实现模块是否在运行时 classpath 上。
     *
     * <p>门户接口本身在 common-starter，实现分散在各 cloud / deeplearning starter。
     * 单模块运行时不具备这些实现，跳过而不是误报门户缺实现。</p>
     *
     * @param portal        门户接口
     * @param markerName    只在实现模块存在时才会注册的扩展名
     * @param module        提示用的模块名
     */
    static void requireImplementation(Class<?> portal, String markerName, String module) {
        Assumptions.assumeTrue(
                ServiceProvider.of(portal).getExtensions().contains(markerName),
                "需要 " + module + " 在运行时 classpath 上（缺少扩展名 " + markerName + "）");
    }

    static DecisionsSetting decisionsSetting(String provider) {
        return DecisionsSetting.builder().provider(provider).appKey("portal-test-key").build();
    }

    static EmbeddingClientSetting embeddingSetting(String provider) {
        return EmbeddingClientSetting.builder().provider(provider).appKey("portal-test-key").build();
    }

    static TranslateClientSetting translateSetting(String provider) {
        return TranslateClientSetting.builder().provider(provider).appKey("portal-test-key").build();
    }

    static TextToAudioClientSetting textToAudioSetting(String provider) {
        return TextToAudioClientSetting.builder().provider(provider).appKey("portal-test-key").build();
    }

    static AudioClientSetting audioSetting(String provider) {
        return AudioClientSetting.builder().provider(provider).appKey("portal-test-key").build();
    }

    static FeatureClientSetting featureSetting(String provider) {
        return FeatureClientSetting.builder().provider(provider).appKey("portal-test-key").build();
    }

    /**
     * 校验能力声明：{@code models()} 与 {@code listModels()} 必须非 null、无 null 项，
     * 且 {@code listModels()} 是 {@code models()} 中非空白 id 的子集（默认实现会过滤空白 id）。
     *
     * @param label    断言上下文标签
     * @param models   能力声明
     * @param modelIds 模型 id 清单
     */
    static void assertModelDeclarations(String label, List<ModelDefinition> models, List<String> modelIds) {
        assertNotNull(models, label + ": models() 不得返回 null");
        assertNotNull(modelIds, label + ": listModels() 不得返回 null");
        Set<String> declared = new HashSet<>();
        for (ModelDefinition definition : models) {
            assertNotNull(definition, label + ": models() 不得含 null 项");
            String id = definition.getId();
            if (id != null && !id.isBlank()) {
                declared.add(id);
            }
        }
        for (String id : modelIds) {
            assertNotNull(id, label + ": listModels() 不得含 null");
            assertFalse(id.isBlank(), label + ": listModels() 不得含空白 id");
            assertTrue(declared.contains(id), label + ": listModels 出现未声明的模型 id " + id);
        }
        assertTrue(modelIds.size() <= models.size(), label + ": listModels 不得多于 models");
    }

    /**
     * 断言集合包含全部期望项，并给出缺失清单。
     *
     * @param expected 期望
     * @param actual   实际
     */
    static void assertContainsAll(Set<String> expected, Set<String> actual) {
        Set<String> missing = new HashSet<>(expected);
        missing.removeAll(actual);
        assertTrue(missing.isEmpty(), "缺少注册名: " + missing + "，实际: " + actual);
    }

    private AiPortalTestSupport() {
    }
}
