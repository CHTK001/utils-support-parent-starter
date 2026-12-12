package com.chua.ssh.support.backup;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.backup.BackupRemoteConfig;
import com.chua.common.support.task.backup.BackupUploader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BackupUploader} 门户测试：SFTP 注册与无凭据显式失败。
 *
 * <p>门户入口 = SPI 按名取 {@code sftp} 实现后 {@code upload(Path, config)}。
 * 真实上传需可达 SFTP 服务器与凭据（C 级，本机无服务器），本类只断言离线
 * 可证结论：注册表、类型标识、未知实现回 {@code null}、空主机配置时上传
 * 显式失败（缺 SSH 运行时依赖时 linkage 失败同样可读），不得静默成功。
 * 真实上传链路标未实测。</p>
 */
class BackupUploaderTest {

    @Test
    void sftpUploaderIsRegistered() {
        Set<String> names = ServiceProvider.of(BackupUploader.class).getExtensions();
        assertTrue(names.contains("SFTP"), "注册表必须含 SFTP，实际 " + names);
        BackupUploader uploader = ServiceProvider.of(BackupUploader.class).getExtension("sftp");
        assertNotNull(uploader);
        assertEquals(SftpBackupUploader.class, uploader.getClass());
        assertEquals("sftp", uploader.type());
        assertNull(ServiceProvider.of(BackupUploader.class).getExtension("no-such-protocol"),
                "未知协议必须返回 null");
    }

    @Test
    void uploadWithoutHostFailsExplicitly(@TempDir Path dir) throws Exception {
        BackupUploader uploader = ServiceProvider.of(BackupUploader.class).getExtension("sftp");
        assertNotNull(uploader);
        Path local = dir.resolve("probe.bak");
        Files.writeString(local, "probe-backup");
        BackupRemoteConfig config = BackupRemoteConfig.builder().build();
        Throwable thrown = assertThrows(Throwable.class,
                () -> uploader.upload(local, config),
                "无主机/凭据时上传必须显式失败");
        String hint = thrown.getClass().getSimpleName() + ": " + thrown.getMessage();
        assertTrue(hint.toLowerCase().contains("host") || hint.toLowerCase().contains("session")
                        || hint.contains("Sftp") || hint.contains("SSH") || hint.contains("sshd"),
                "失败信息必须可定位到连接/配置问题，实际 " + hint);
    }
}
