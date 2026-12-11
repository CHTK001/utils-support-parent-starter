package com.chua.deeplearning.support.safetensors;

import com.chua.common.support.ai.chat.ModelDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * qwen_svg 模型目录门户测试。
 *
 * <p>接入 Qwen-SVG 的对外可见性由两个门户决定：注册表按类型检索、对话客户端的模型清单。
 * 权重是否发布不影响这两条（未发布时运行时才报未就绪），所以这里断言目录行为。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class QwenSvgModelCatalogTest {

    /**
     * 注册表按 qwen_svg 类型能查到 qwen-svg，且来源为 huggingface。
     */
    @Test
    void registryExposesQwenSvgType() {
        List<SafeTensorModelRegistry.ModelEntry> entries = SafeTensorModelRegistry.byType("qwen_svg");
        assertEquals(1, entries.size(), "qwen_svg 类型应只有 1 个条目");
        assertEquals("qwen-svg", entries.get(0).id());
        assertEquals("huggingface", entries.get(0).source());
        assertNotNull(SafeTensorModelRegistry.byId("qwen-svg").orElse(null));
        assertTrue(SafeTensorModelRegistry.allTypes().contains("qwen_svg"));
    }

    /**
     * 对话客户端的模型清单包含 qwen-svg。
     */
    @Test
    void chatClientListsQwenSvgModel() {
        SafeTensorChatClient client = new SafeTensorChatClient(null);
        boolean listed = client.models().stream()
                .map(ModelDefinition::getId)
                .anyMatch("qwen-svg"::equals);
        assertTrue(listed, "models() 应包含 qwen-svg");
    }
}
