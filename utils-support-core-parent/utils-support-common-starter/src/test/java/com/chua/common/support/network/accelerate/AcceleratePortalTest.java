package com.chua.common.support.network.accelerate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link AcceleratePortal} 加速门户单元测试。
 *
 * <p>覆盖内置三个节点、自定义前缀/模板、非 GitHub 地址放行、已加速幂等、
 * 默认节点选择与候选链顺序。全部为纯 Java 断言，不访问网络。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class AcceleratePortalTest {

    /**
     * GitHub Release 资产地址
     */
    private static final String RELEASE = "https://github.com/o/r/releases/download/v1/a.zip";

    @BeforeEach
    void resetProperties() {
        clearProperties();
    }

    @AfterEach
    void clearProperties() {
        System.clearProperty(AcceleratePortal.ENABLED_PROPERTY);
        System.clearProperty(AcceleratePortal.DEFAULT_PROPERTY);
        for (String name : List.of("gh-proxy", "gh-proxy-org", "ghfast", "custom")) {
            System.clearProperty(AbstractPrefixAccelerator.BASE_PROPERTY_PREFIX + name + ".base");
        }
    }

    @Test
    void spiRegistersAllBuiltinAccelerators() {
        List<String> names = AcceleratePortal.names();
        assertTrue(names.contains("gh-proxy"), "应注册 gh-proxy: " + names);
        assertTrue(names.contains("gh-proxy-org"), "应注册 gh-proxy-org: " + names);
        assertTrue(names.contains("ghfast"), "应注册 ghfast: " + names);
        assertTrue(names.contains("custom"), "应注册 custom: " + names);
    }

    @Test
    void prefixesWithEachBuiltinNode() {
        assertEquals("https://gh-proxy.com/" + RELEASE, AcceleratePortal.accelerate(RELEASE, "gh-proxy"));
        assertEquals("https://gh-proxy.org/" + RELEASE, AcceleratePortal.accelerate(RELEASE, "gh-proxy-org"));
        assertEquals("https://ghfast.top/" + RELEASE, AcceleratePortal.accelerate(RELEASE, "ghfast"));
    }

    @Test
    void defaultAcceleratorIsGhProxy() {
        assertEquals("gh-proxy", AcceleratePortal.defaultName());
        assertEquals("https://gh-proxy.com/" + RELEASE, AcceleratePortal.accelerate(RELEASE));
    }

    @Test
    void defaultAcceleratorFollowsProperty() {
        System.setProperty(AcceleratePortal.DEFAULT_PROPERTY, "ghfast");
        assertEquals("ghfast", AcceleratePortal.defaultName());
        assertEquals("https://ghfast.top/" + RELEASE, AcceleratePortal.accelerate(RELEASE));
    }

    @Test
    void unknownNameFallsBackToDefault() {
        assertEquals("https://gh-proxy.com/" + RELEASE, AcceleratePortal.accelerate(RELEASE, "no-such-node"));
    }

    @Test
    void customNodeFromPropertyWithTemplate() {
        System.setProperty(AbstractPrefixAccelerator.BASE_PROPERTY_PREFIX + "custom.base",
                "https://mirror.example/fetch?u={url}");
        assertEquals("https://mirror.example/fetch?u=" + RELEASE, AcceleratePortal.accelerate(RELEASE, "custom"));
    }

    @Test
    void customNodeFromConstructorAcceptsNonGithubHost() {
        CustomUrlAccelerator accelerator = new CustomUrlAccelerator("https://mirror.example/");
        String hf = "https://huggingface.co/o/r/resolve/main/a.bin";
        assertEquals("https://mirror.example/" + hf, accelerator.accelerate(hf));
    }

    @Test
    void customNodeWithoutBaseIsNoop() {
        CustomUrlAccelerator accelerator = new CustomUrlAccelerator();
        assertEquals(RELEASE, accelerator.accelerate(RELEASE));
    }

    @Test
    void nonGithubHostIsNotRewrittenByBuiltinNodes() {
        String hf = "https://huggingface.co/o/r/resolve/main/a.bin";
        assertEquals(hf, AcceleratePortal.accelerate(hf, "gh-proxy"));
        assertEquals(hf, AcceleratePortal.accelerate(hf));
    }

    @Test
    void githubRawAndApiHostsAreRewritten() {
        String raw = "https://raw.githubusercontent.com/o/r/main/README.md";
        assertEquals("https://gh-proxy.com/" + raw, AcceleratePortal.accelerate(raw, "gh-proxy"));

        String api = "https://api.github.com/repos/o/r/releases";
        assertEquals("https://ghfast.top/" + api, AcceleratePortal.accelerate(api, "ghfast"));
    }

    @Test
    void lookalikeHostIsNotTreatedAsGithub() {
        String spoof = "https://github.com.evil.example/payload.zip";
        assertEquals(spoof, AcceleratePortal.accelerate(spoof, "gh-proxy"));
        assertFalse(AbstractPrefixAccelerator.isGithub(spoof));
    }

    @Test
    void alreadyAcceleratedUrlIsNotDoubleWrapped() {
        String accelerated = "https://ghfast.top/" + RELEASE;
        assertEquals(accelerated, AcceleratePortal.accelerate(accelerated, "gh-proxy"));
        assertTrue(AbstractPrefixAccelerator.isAccelerated(accelerated));
    }

    @Test
    void disabledPortalReturnsOriginal() {
        System.setProperty(AcceleratePortal.ENABLED_PROPERTY, "false");
        assertFalse(AcceleratePortal.enabled());
        assertEquals(RELEASE, AcceleratePortal.accelerate(RELEASE));
        assertEquals(List.of(RELEASE), AcceleratePortal.candidates(RELEASE));
    }

    @Test
    void candidatesAreOrderedAndDistinctWithOriginalLast() {
        System.setProperty(AcceleratePortal.DEFAULT_PROPERTY, "ghfast");
        List<String> candidates = AcceleratePortal.candidates(RELEASE);

        assertEquals("https://ghfast.top/" + RELEASE, candidates.get(0));
        assertEquals(RELEASE, candidates.get(candidates.size() - 1));
        assertEquals(candidates.size(), candidates.stream().distinct().count());
        assertTrue(candidates.contains("https://gh-proxy.com/" + RELEASE));
        assertTrue(candidates.contains("https://gh-proxy.org/" + RELEASE));
        assertNotEquals(candidates.get(0), candidates.get(1));
    }

    @Test
    void basePropertyOverridesBuiltinNode() {
        System.setProperty(AbstractPrefixAccelerator.BASE_PROPERTY_PREFIX + "ghfast.base", "https://fast.example/");
        assertEquals("https://fast.example/" + RELEASE, AcceleratePortal.accelerate(RELEASE, "ghfast"));
        assertTrue(AbstractPrefixAccelerator.isAccelerated("https://fast.example" + "/x"));
        assertEquals("https://fast.example/x", AcceleratePortal.accelerate("https://fast.example/x", "ghfast"));
    }

    @Test
    void blankAndRelativeUrlsAreReturnedAsIs() {
        assertEquals("", AcceleratePortal.accelerate("", "gh-proxy"));
        assertEquals("/relative/path.zip", AcceleratePortal.accelerate("/relative/path.zip", "gh-proxy"));
        assertEquals("ftp://example.com/a.zip", AcceleratePortal.accelerate("ftp://example.com/a.zip", "custom"));
    }
}
