package com.chua.crypto.support.store;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.crypto.support.CryptoSetting;
import com.chua.crypto.support.key.SecretKeyMaterial;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SecretKeyStore} 门户测试：file 载体的真实落盘往返。
 *
 * <p>门户入口 = SPI 按名取 {@code file} 实现后 {@code save/load/exists/destroy}，
 * 配置经 {@link CryptoSetting#setKeyFile} 指向临时目录的密钥文件。
 * 断言落在业务结论上：注册表、缺失时 load 为 null、保存后文件真实存在且
 * 载入的主密钥与保存时逐字节一致、销毁后不存在。文件内只有 KEK 封装密文
 * （122 字节量级），无明文主密钥落盘。</p>
 */
class SecretKeyStoreTest {

    private static CryptoSetting setting(Path keyFile) {
        CryptoSetting setting = new CryptoSetting();
        setting.setKeyFile(keyFile.toString());
        return setting;
    }

    @Test
    void fileStoreIsRegistered() {
        Set<String> names = ServiceProvider.of(SecretKeyStore.class).getExtensions();
        assertTrue(names.contains("FILE"), "注册表必须含 FILE，实际 " + names);
        SecretKeyStore store = ServiceProvider.of(SecretKeyStore.class).getExtension("file");
        assertNotNull(store);
        assertEquals(FileSecretKeyStore.class, store.getClass());
    }

    @Test
    void saveLoadDestroyRoundTrips(@TempDir Path dir) throws Exception {
        SecretKeyStore store = ServiceProvider.of(SecretKeyStore.class).getExtension("file");
        assertNotNull(store);
        Path keyFile = dir.resolve("master.key");
        CryptoSetting setting = setting(keyFile);

        assertFalse(store.exists(setting), "落盘前载体必须不存在");
        assertNull(store.load(setting), "载体不存在时 load 必须返回 null");

        SecretKeyMaterial material = SecretKeyMaterial.generate();
        assertEquals(32, material.copyKey().length, "AES-256 主密钥必须 32 字节");
        assertEquals(8, material.keyId().length, "密钥标识必须 8 字节");
        store.save(material, setting);

        assertTrue(store.exists(setting), "保存后载体必须存在");
        assertTrue(Files.exists(keyFile), "密钥文件必须真实落盘");
        assertTrue(Files.size(keyFile) > 0, "密钥文件必须非空（封装密文）");
        assertFalse(Arrays.equals(material.copyKey(), Files.readAllBytes(keyFile)),
                "落盘内容不得是明文主密钥原文");

        SecretKeyMaterial loaded = store.load(setting);
        assertNotNull(loaded, "保存后 load 必须读回材料");
        assertArrayEquals(material.copyKey(), loaded.copyKey(),
                "载入的主密钥必须与保存时逐字节一致");
        assertArrayEquals(material.keyId(), loaded.keyId(), "密钥标识必须一致");

        store.destroy(setting);
        assertFalse(store.exists(setting), "销毁后载体必须不存在");
        assertNull(store.load(setting), "销毁后 load 必须返回 null");
        material.close();
        loaded.close();
    }
}
