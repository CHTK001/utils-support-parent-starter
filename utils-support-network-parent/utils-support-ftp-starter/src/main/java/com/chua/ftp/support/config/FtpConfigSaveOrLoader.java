package com.chua.ftp.support.config;

import com.chua.common.support.config.loader.AbstractConfigSaveOrLoader;
import com.chua.common.support.config.loader.ConfigSaveLoadSetting;
import com.chua.common.support.config.loader.ConfigSaveResult;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.ftp.support.client.FtpClient;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Optional;

/**
 * 基于 FTP/FTPS 的配置保存/加载器。
 *
 * <p>使用 {@link FtpClient} 将配置数据持久化到远程 FTP 服务器：
 * 保存走输入流直传，加载走输出流直读，无需本地临时文件。
 * 作为 {@link com.chua.common.support.config.loader.ConfigSaveOrLoader} 的 SPI 实现。</p>
 *
 * <p>连接参数取自 {@link ConfigSaveLoadSetting}：{@code endpoint} 支持
 * {@code ftp://host:port} / {@code host} / {@code host:port} 三种形态（默认端口 21），
 * {@code basePath} 为远端根目录（默认 {@code /}），用户名密码同 setting；
 * {@code setting} 带 ssl 开关时由 FTP 客户端构建器按 FTPS 处理。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("ftp")
public class FtpConfigSaveOrLoader extends AbstractConfigSaveOrLoader {

    /**
     * 默认 FTP 端口。
     */
    private static final int DEFAULT_PORT = 21;

    /**
     * 远端根目录缺省值。
     */
    private static final String DEFAULT_BASE_PATH = "/";

    /**
     * FTP 客户端（惰性连接）。
     */
    private FtpClient client;

    /**
     * 远端根目录。
     */
    private final String basePath;

    /**
     * 创建 ftp配置保存或加载 实例。
     *
     * @param setting 连接与存储设置（endpoint 必填）
     */
    public FtpConfigSaveOrLoader(ConfigSaveLoadSetting setting) {
        super(setting != null ? setting : ConfigSaveLoadSetting.builder().build());
        if (setting == null || setting.getEndpoint() == null || setting.getEndpoint().isBlank()) {
            throw new IllegalArgumentException("FTP 配置必须指定 endpoint");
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
            client = FtpClient.builder()
                    .host(hostPort[0])
                    .port(Integer.parseInt(hostPort[1]))
                    .username(setting.getUsername() != null ? setting.getUsername() : "")
                    .password(setting.getPassword() != null ? setting.getPassword() : "")
                    .connectTimeout((int) Math.max(1, setting.getConnectTimeoutMillis()))
                    .build()
                    .connect();
        }
    }

    /**
     * 解析 endpoint 为 host 与 port。
     *
     * @param endpoint {@code ftp://host:port} / {@code host} / {@code host:port}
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
     * 保存Bytes：输入流直传到远端文件。
     */
    @Override
    public ConfigSaveResult saveBytes(String key, byte[] content) {
        try {
            ensureConnected();
            byte[] data = content != null ? content : new byte[0];
            String remote = remotePath(key);
            client.upload().stream(new ByteArrayInputStream(data)).remote(remote).exec();
            return success(key, remote, data.length);
        } catch (Exception e) {
            log.error("FTP 保存配置失败: key={}", key, e);
            return failure(key, e.getMessage());
        }
    }

    /**
     * 加载Bytes：远端文件直读到字节数组。
     */
    @Override
    public Optional<byte[]> loadBytes(String key) {
        try {
            ensureConnected();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            client.download().remote(remotePath(key)).stream(out).exec();
            return Optional.of(out.toByteArray());
        } catch (Exception e) {
            log.debug("FTP 加载配置失败: key={}", key);
            return Optional.empty();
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
            log.error("FTP 删除配置失败: key={}", key, e);
            return false;
        }
    }

    /**
     * 关闭：断开 FTP 连接。
     */
    @Override
    public void close() {
        if (client != null) {
            try {
                client.close();
            } catch (Exception e) {
                log.debug("[ftp] 关闭 FTP 客户端失败，已忽略: {}", e.getMessage());
            }
            client = null;
        }
    }
}
