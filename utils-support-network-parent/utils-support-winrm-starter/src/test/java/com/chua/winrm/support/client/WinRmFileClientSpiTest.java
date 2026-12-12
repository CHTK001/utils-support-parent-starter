package com.chua.winrm.support.client;

import com.chua.common.support.network.protocol.ClientSetting;
import com.chua.common.support.network.protocol.client.FileClient;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileClient} 门户测试（WinRM 一侧）：带参构造与空参拒绝。
 *
 * <p>门户入口 = SPI 目录可枚举（索引名 WINRMSPI）+ 带 {@link ClientSetting}
 * 参数的 {@code getNewExtension}。SFTP 一侧在 ssh-starter 的同名门户类覆盖。
 * 真实文件读写需可达 WinRM/SFTP 服务（C 级，本机无服务器），本类只断言
 * 离线可证结论：注册表含 WINRMSPI、带参可取到实现类、空参构造显式拒绝。
 * 真实连通与文件往返标未实测。</p>
 */
class WinRmFileClientSpiTest {

    @Test
    void winrmSpiIsRegistered() {
        Set<String> names = ServiceProvider.of(FileClient.class).getExtensions();
        assertTrue(names.contains("WINRMSPI"), "注册表必须含 WINRMSPI，实际 " + names);
    }

    @Test
    void parameterizedExtensionCreatesClient() {
        ClientSetting setting = ClientSetting.builder()
                .host("127.0.0.1")
                .port(5985)
                .username("probe")
                .password("probe")
                .build();
        // 索引为裸类名（无别名），按类名大小写不敏感取带参实例
        FileClient client = ServiceProvider.of(FileClient.class).getNewExtension("winrmspi", setting);
        assertNotNull(client, "带参必须能取到 WinRM 文件客户端");
        assertEquals(WinRmFileClientSpi.class, client.getClass());
        client.closeQuietly();
    }

    @Test
    void nullSettingIsRejected() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> new WinRmFileClientSpi(null),
                "空 ClientSetting 必须显式拒绝");
        assertTrue(thrown.getMessage().contains("ClientSetting"),
                "失败信息必须点名配置，实际 " + thrown.getMessage());
    }
}
