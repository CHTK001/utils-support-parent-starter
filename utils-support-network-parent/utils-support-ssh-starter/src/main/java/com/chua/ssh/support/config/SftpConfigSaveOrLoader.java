package com.chua.ssh.support.config;

import com.chua.common.support.config.loader.AbstractConfigSaveOrLoader;
import com.chua.common.support.config.loader.ConfigSaveLoadSetting;
import com.chua.common.support.config.loader.ConfigSaveResult;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.ssh.support.client.SftpClient;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 基于 SFTP 的配置保存/加载器。
 *
 * <p>使用 {@link SftpClient} 将配置数据持久化到远程 SFTP 服务器：
 * 保存走「本地临时文件 → 上传 → 删除临时文件」，加载走「下载到临时文件 → 读字节 → 删除」。
 * 作为 {@link com.chua.common.support.config.loader.ConfigSaveOrLoader} 的 SPI 实现。</p>
 *
 * <p>连接参数取自 {@link ConfigSaveLoadSetting}：{@code endpoint} 支持
 * {@code sftp://host:port} / {@code host} / {@code host:port} 三种形态（默认端口 22），
 * {@code basePath} 为远端根目录（默认 {@code /}），用户名密码同 setting。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("sftp")
public class SftpConfigSaveOrLoader extends AbstractConfigSaveOrLoader {

    /**
     * 默认 SSH 端口。
     */
    private static final int DEFAULT_PORT = 22;

    /**
     * 远端根目录缺省值。
     */
    private static final String DEFAULT_BASE_PATH = "/";

    /**
     * SFTP 客户端（惰性连接）。
     */
    private SftpClient client;

    /**
     * 远端根目录。
     */
    private final String basePath;

    /**
     * 创建 sftp配置保存或加载 实例。
     *
     * @param setting 连接与存储设置（endpoint 必填）
     */
    public SftpConfigSaveOrLoader(ConfigSaveLoadSetting setting) {
        super(setting != null ? setting : ConfigSaveLoadSetting.builder().build());
        if (setting == null || setting.getEndpoint() == null || setting.getEndpoint().isBlank()) {
            throw new IllegalArgumentException("SFTP 配置必须指定 endpoint");
        }
        this.basePath = setting.getBasePath() != null && !setting.getBasePath().isBlank()
                ? setting.getBasePath() : DEFAULT_BASE_PATH;
    }

    /**
     * 确保已连接（惰性建立，首次操作时触发）。
     */
    private void ensureConnected() {
        if (client == null) {
            String[] hostPort = parseHostPort(setting.getEndpoint());
            int connectTimeoutSec = Math.max(1, (int) Math.ceil(setting.getConnectTimeoutMillis() / 1000.0));
            client = SftpClient.builder()
                    .host(hostPort[0])
                    .port(Integer.parseInt(hostPort[1]))
                    .username(setting.getUsername() != null ? setting.getUsername() : "")
                    .password(setting.getPassword() != null ? setting.getPassword() : "")
                    .connectTimeout(connectTimeoutSec)
                    .build()
                    .connect();
        }
    }

    /**
     * 解析 endpoint 为 host 与 port。
     *
     * @param endpoint {@code sftp://host:port} / {@code host} / {@code host:port}
     * @return 长度为 2 的数组 [host, port]
     */
    private static String[] parseHostPort(String endpoint) {
        String value = endpoint.trim();
        int schemeIdx = value.indexOf("://");
        if (schemeIdx >= 0) {
            value = value.substring(schemeIdx + 3);
        }
        int colon = value.lastIndexOf(':');
        if (colon < 0) {
            return new String[]{value, String.valueOf(DEFAULT_PORT)};
        }
        return new String[]{value.substring(0, colon), value.substring(colon + 1)};
    }

    /**
     * 远端完整路径（basePath + 规范化 key）。
     *
     * @param key 配置键
     * @return 远端路径
     */
    private String remotePath(String key) {
        String normalized = normalizeKey(key);
        if (DEFAULT_BASE_PATH.equals(basePath)) {
            return "/" + normalized;
        }
        String base = basePath.endsWith("/") ? basePath : basePath + "/";
        return base + normalized;
    }

    /**
     * 保存Bytes：写本地临时文件 → 上传 → 删除临时文件。
     */
    @Override
    public ConfigSaveResult saveBytes(String key, byte[] content) {
        Path tmp = null;
        try {
            ensureConnected();
            byte[] data = content != null ? content : new byte[0];
            tmp = Files.createTempFile("chua-sftp-cfg-", ".tmp");
            Files.write(tmp, data);
            String remote = remotePath(key);
            client.mkdir().path(parentOf(remote)).recursive(true).exec();
            client.upload().local(tmp.toString()).remote(remote).exec();
            return success(key, remote, data.length);
        } catch (Exception e) {
            log.error("SFTP 保存配置失败: key={}", key, e);
            return failure(key, e.getMessage());
        } finally {
            deleteQuietly(tmp);
        }
    }

    /**
     * 加载Bytes：下载到临时文件 → 读字节 → 删除。
     */
    @Override
    public Optional<byte[]> loadBytes(String key) {
        Path tmp = null;
        try {
            ensureConnected();
            tmp = Files.createTempFile("chua-sftp-cfg-", ".tmp");
            String remote = remotePath(key);
            client.download().remote(remote).local(tmp.toString()).exec();
            return Optional.of(Files.readAllBytes(tmp));
        } catch (Exception e) {
            log.debug("SFTP 加载配置失败: key={}", key);
            return Optional.empty();
        } finally {
            deleteQuietly(tmp);
        }
    }

    /**
     * 删除远端文件。
     */
    @Override
    public boolean delete(String key) {
        try {
            ensureConnected();
            client.rm().path(remotePath(key)).exec();
            return true;
        } catch (Exception e) {
            log.error("SFTP 删除配置失败: key={}", key, e);
            return false;
        }
    }

    /**
     * 关闭：断开 SFTP 连接。
     */
    @Override
    public void close() {
        if (client != null) {
            try {
                client.close();
            } catch (Exception e) {
                log.debug("[sftp] 关闭 SFTP 客户端失败，已忽略: {}", e.getMessage());
            }
            client = null;
        }
    }

    /**
     * 取路径的父目录（保持以 / 结尾的根形态）。
     *
     * @param path 远端路径
     * @return 父目录
     */
    private static String parentOf(String path) {
        int idx = path.lastIndexOf('/');
        if (idx <= 0) {
            return "/";
        }
        return path.substring(0, idx);
    }

    /**
     * 静默删除临时文件。
     *
     * @param path 临时文件
     */
    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.debug("[sftp] 删除临时文件失败: {}", path);
        }
    }
}
