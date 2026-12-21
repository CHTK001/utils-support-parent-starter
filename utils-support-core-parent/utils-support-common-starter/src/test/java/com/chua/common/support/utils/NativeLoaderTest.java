package com.chua.common.support.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link NativeLoader} 门户测试：真实 classpath 资源抽取，不加载平台动态库。
 */
class NativeLoaderTest {

    @Test
    void resourceFingerprintAndBasePathArePartOfTheLoadCache(@TempDir Path target) throws Exception {
        Path first = target.resolve("first");
        Path second = target.resolve("second");

        NativeLoader.of("native-loader-cache-test")
                .basePath("native-loader-test/v1/")
                .glob("lib-cache.resource")
                .toTarget(first)
                .extractOnly(true)
                .load();
        NativeLoader.of("native-loader-cache-test")
                .basePath("native-loader-test/v2/")
                .glob("lib-cache.resource")
                .toTarget(second)
                .extractOnly(true)
                .load();

        assertEquals("version-one\n", Files.readString(first.resolve("lib-cache.resource")));
        assertEquals("version-two\n", Files.readString(second.resolve("lib-cache.resource")));
    }

    @Test
    void onlyMatchedResourcesArePublished(@TempDir Path target) throws Exception {
        NativeLoader.of("native-loader-exact-match-test")
                .basePath("native-loader-test/exact/")
                .glob("lib-only-a.resource")
                .toTarget(target)
                .extractOnly(true)
                .load();

        assertTrue(Files.isRegularFile(target.resolve("lib-only-a.resource")));
        assertFalse(Files.exists(target.resolve("lib-only-b.resource")));
        assertFalse(Files.exists(target.resolve(".native-loader")));
    }
}
