package com.chua.deeplearning.support.safetensors;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mirage 模型目录门户测试。
 *
 * <p>对外可见性由注册表按类型检索决定；本机是否装了 `cactus-compute` 引擎
 * 不影响目录行为（未装时运行时才报未就绪），所以这里只断言目录与类型解析。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class MirageModelCatalogTest {

    /**
     * 注册表按 vlm 类型能查到 mirage，且来源为 huggingface。
     */
    @Test
    void registryExposesMirageAsVlm() {
        List<SafeTensorModelRegistry.ModelEntry> entries = SafeTensorModelRegistry.byType("vlm");
        boolean listed = entries.stream().anyMatch(e -> "mirage".equals(e.id()));
        assertTrue(listed, "vlm 类型应包含 mirage");
        SafeTensorModelRegistry.ModelEntry mirage = SafeTensorModelRegistry.byId("mirage").orElse(null);
        assertNotNull(mirage);
        assertEquals("vlm", mirage.type());
        assertEquals("huggingface", mirage.source());
        assertTrue(SafeTensorModelRegistry.allTypes().contains("vlm"));
    }

    /**
     * 裸名 mirage（未先查注册表）经 guessType 仍解析为 vlm，不落到默认 llm。
     */
    @Test
    void guessTypeResolvesMirageToVlm() {
        assertEquals("vlm", SafeTensorModelRegistry.resolveType("mirage"));
        assertEquals("vlm", SafeTensorModelRegistry.resolveType("Cactus-Compute/mirage"));
    }
}
