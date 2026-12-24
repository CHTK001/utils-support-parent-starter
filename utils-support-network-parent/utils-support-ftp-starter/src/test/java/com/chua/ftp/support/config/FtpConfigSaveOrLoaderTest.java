package com.chua.ftp.support.config;

import com.chua.common.support.config.loader.ConfigSaveLoadSetting;
import com.chua.common.support.config.loader.ConfigSaveOrLoader;
import com.chua.common.support.config.loader.ConfigSaveResult;
import com.chua.common.support.network.ftp.FtpConfig;
import com.chua.common.support.network.ftp.FtpServer;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.ftp.support.client.FtpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link FtpConfigSaveOrLoader} 集成测试：真实 FTP 服务器上的
 * 保存/加载/删除/覆盖、SPI 解析与连接关闭。
 *
 * <p>连接凭据来自环境变量（避免口令入库）：
 * {@code FTP_TEST_HOST}（默认 achtk.cu.ma）、{@code FTP_TEST_PORT}（默认 21）、
 * {@code FTP_TEST_USERNAME}（默认 chtk）、{@code FTP_TEST_PASSWORD}（必填）、
 * {@code FTP_TEST_BASEPATH}（缺省 /）。</p>
 *
 * <p>注意：测试账号为 Pure-FTPd 虚拟用户，登录后被 chroot 到其主目录
 * （宿主机 {@code /home/epckmfsr/domains/achtk.cu.ma/public_ftp}），
 * 因此 FTP 会话内的根目录即 {@code /}，basePath 缺省取 {@code /}；
 * 若目标服务器未做 chroot，可用 {@code FTP_TEST_BASEPATH} 覆盖。</p>
 *
 * <p>未设置 {@code FTP_TEST_PASSWORD} 时网络类用例跳过（assumeTrue），
 * 仅离线用例（构造校验）照常执行。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class FtpConfigSaveOrLoaderTest {

    /**
     * 测试用 FTP 主机（缺省值，可被环境变量覆盖）。
     */
    private static final String DEFAULT_HOST = "achtk.cu.ma";

    /**
     * 测试用 FTP 端口（缺省值，可被环境变量覆盖）。
     */
    private static final String DEFAULT_PORT = "21";

    /**
     * 测试用用户名（缺省值，可被环境变量覆盖）。
     */
    private static final String DEFAULT_USERNAME = "chtk";

    /**
     * 测试用远端根目录（缺省值，可被环境变量覆盖）。
     *
     * <p>测试账号被 chroot 到 public_ftp，FTP 会话内根目录即 {@code /}。</p>
     */
    private static final String DEFAULT_BASE_PATH = "/";

    /**
     * 本轮测试的键前缀（UUID，避免与其他运行并发冲突）。
     */
    private static final String KEY_PREFIX = "chua-ftp-test/" + UUID.randomUUID() + "/";

    /**
     * 本轮已写入的键（收尾统一删除）。
     */
    private final List<String> writtenKeys = new ArrayList<>();

    /**
     * 读取环境变量，缺省回落。
     *
     * @param name     变量名
     * @param fallback 缺省值
     * @return 变量值或缺省值
     */
    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value != null && !value.isBlank() ? value.trim() : fallback;
    }

    /**
     * 断言网络类用例的前置条件（凭据齐全）成立，否则跳过。
     */
    private static void assumeReachable() {
        assumeTrue(env("FTP_TEST_PASSWORD", null) != null,
                "未设置 FTP_TEST_PASSWORD，跳过真实 FTP 集成用例");
    }

    /**
     * 构建指向测试服务器的设置对象。
     *
     * @return 设置对象
     */
    private static ConfigSaveLoadSetting serverSetting() {
        return ConfigSaveLoadSetting.builder()
                .endpoint(env("FTP_TEST_HOST", DEFAULT_HOST) + ":" + env("FTP_TEST_PORT", DEFAULT_PORT))
                .basePath(env("FTP_TEST_BASEPATH", DEFAULT_BASE_PATH))
                .username(env("FTP_TEST_USERNAME", DEFAULT_USERNAME))
                .password(env("FTP_TEST_PASSWORD", ""))
                .connectTimeoutMillis(15_000)
                .readTimeoutMillis(15_000)
                .build();
    }

    /**
     * 预建远端键前缀目录（FTP 上传不自动建目录，逐段 MKD；已存在时忽略失败）。
     *
     * <p>注意段间必须补 {@code /}：首段拼出 {@code /chua-ftp-test} 后若不补斜杠，
     * 次段会拼成 {@code /chua-ftp-test<uuid>} 这种平级目录，与保存实际写入的
     * {@code /chua-ftp-test/<uuid>/} 不一致，导致上传 553。</p>
     */
    @BeforeEach
    void ensureRemoteDir() {
        if (env("FTP_TEST_PASSWORD", null) == null) {
            return;
        }
        ConfigSaveLoadSetting setting = serverSetting();
        String[] hostPort = parseHostPort(setting.getEndpoint());
        String base = setting.getBasePath();
        if (base == null || base.isBlank()) {
            base = "/";
        }
        String dir = base.endsWith("/") ? base : base + "/";
        try (FtpClient client = FtpClient.builder()
                .host(hostPort[0])
                .port(Integer.parseInt(hostPort[1]))
                .username(setting.getUsername())
                .password(setting.getPassword())
                .connectTimeout(15_000)
                .build()
                .connect()) {
            for (String segment : KEY_PREFIX.split("/")) {
                if (segment.isEmpty()) {
                    continue;
                }
                dir = dir + segment + "/";
                try {
                    client.mkdir().path(dir).exec();
                } catch (RuntimeException e) {
                    System.err.println("[ftp-test] 预建目录失败（已存在则忽略）segment=" + segment
                            + " : " + e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException("预建远端目录失败: " + e.getMessage(), e);
        }
    }

    /**
     * 收尾：删除本轮写入的远端文件（失败仅记录，不影响测试结论）。
     */
    @AfterEach
    void tearDown() {
        for (String key : writtenKeys) {
            try {
                new FtpConfigSaveOrLoader(serverSetting()).delete(key);
            } catch (RuntimeException e) {
                System.err.println("[ftp-test] 清理失败 key=" + key + " : " + e.getMessage());
            }
        }
    }

    /**
     * 构造校验：endpoint 缺失/空白一律拒绝（不发起连接）。
     */
    @Test
    void constructorRejectsBlankEndpoint() {
        assertThrows(IllegalArgumentException.class,
                () -> new FtpConfigSaveOrLoader(
                        ConfigSaveLoadSetting.builder().build()));
        assertThrows(IllegalArgumentException.class,
                () -> new FtpConfigSaveOrLoader(
                        ConfigSaveLoadSetting.builder().endpoint("   ").build()));
        assertThrows(IllegalArgumentException.class,
                () -> new FtpConfigSaveOrLoader(null));
    }

    /**
     * SPI 解析：扩展名注册可见（{@code getExtensions()} 含 FTP），
     * {@code getNewExtension} 按设置实例化并保留参数。
     *
     * <p>本实现构造器必须携带 {@link ConfigSaveLoadSetting}，因此只走
     * {@code getNewExtension(name, setting)} 口径；{@code getExtension(name)}
     * 走无参实例化，对带参构造实现返回 null，属设计行为而非缺陷。</p>
     */
    @Test
    void spiResolvesFtpExtension() throws Exception {
        Path home = Files.createTempDirectory("ftp-spi-home-");
        FtpServer server = startLocalServer(home);
        ConfigSaveOrLoader created = null;
        ConfigSaveOrLoader upper = null;
        try {
            ConfigSaveLoadSetting setting = localSetting(server);
            created = ServiceProvider.of(ConfigSaveOrLoader.class).getNewExtension("ftp", setting);
            upper = ServiceProvider.of(ConfigSaveOrLoader.class).getNewExtension("FTP", setting);
            assertInstanceOf(FtpConfigSaveOrLoader.class, created, "getNewExtension 应按设置实例化");
            assertInstanceOf(FtpConfigSaveOrLoader.class, upper, "扩展名查询应大小写不敏感");

            byte[] content = "spi-ftp-body".getBytes(StandardCharsets.UTF_8);
            ConfigSaveResult saved = created.saveBytes("spi-ftp.txt", content);
            assertTrue(saved.isSuccess(), "经 SPI 取出的加载器保存应成功: " + saved.getMessage());
            assertArrayEquals(content, upper.loadBytes("spi-ftp.txt").orElseThrow(),
                    "大写别名取出的加载器必须读回同一文件");
        } finally {
            if (created != null) {
                created.close();
            }
            if (upper != null) {
                upper.close();
            }
            server.stop();
        }
    }

    /**
     * 保存→加载往返：字节内容一致，结果含大小；同名覆盖后读到新内容。
     */
    @Test
    void saveLoadRoundTrip() {
        assumeReachable();
        FtpConfigSaveOrLoader loader = new FtpConfigSaveOrLoader(serverSetting());
        String key = KEY_PREFIX + "round-trip";
        writtenKeys.add(key);

        byte[] first = "hello ftp-save-or-loader".getBytes(StandardCharsets.UTF_8);
        ConfigSaveResult saved = loader.saveBytes(key, first);
        assertTrue(saved.isSuccess(), "保存应成功: " + saved.getMessage());
        assertEquals(first.length, saved.getSize(), "结果应携带字节数");
        assertEquals(key, saved.getKey());

        Optional<byte[]> loaded = loader.loadBytes(key);
        assertTrue(loaded.isPresent(), "保存后应能加载");
        assertArrayEquals(first, loaded.get(), "往返内容应一致");

        byte[] second = "second-version-with-longer-body".getBytes(StandardCharsets.UTF_8);
        ConfigSaveResult overwritten = loader.saveBytes(key, second);
        assertTrue(overwritten.isSuccess(), "覆盖保存应成功");
        assertArrayEquals(second, loader.loadBytes(key).orElseThrow(),
                "覆盖后应读到新内容");
    }

    /**
     * 加载不存在的键：返回空 Optional（不抛异常）。
     */
    @Test
    void loadMissingKeyReturnsEmpty() {
        assumeReachable();
        FtpConfigSaveOrLoader loader = new FtpConfigSaveOrLoader(serverSetting());
        assertFalse(loader.loadBytes(KEY_PREFIX + "not-exists").isPresent(),
                "不存在的键应返回空");
    }

    /**
     * 删除：保存后删除成功，再加载为空。
     */
    @Test
    void deleteRemovesRemoteFile() {
        assumeReachable();
        FtpConfigSaveOrLoader loader = new FtpConfigSaveOrLoader(serverSetting());
        String key = KEY_PREFIX + "delete-me";
        writtenKeys.add(key);

        assertTrue(loader.saveBytes(key, "temporary".getBytes(StandardCharsets.UTF_8)).isSuccess(),
                "预保存应成功");
        assertTrue(loader.delete(key), "删除应成功");
        assertFalse(loader.loadBytes(key).isPresent(), "删除后加载应为空");
    }

    /**
     * 关闭重置连接：重复关闭安全，关闭后再次加载应自动重连并读回同一内容。
     */
    @Test
    void closeResetsConnectionAndNextLoadReconnects(@TempDir Path home) throws Exception {
        FtpServer server = startLocalServer(home);
        FtpConfigSaveOrLoader loader = null;
        try {
            loader = new FtpConfigSaveOrLoader(localSetting(server));
            String key = "close-reload.txt";
            byte[] content = "close-reload-body".getBytes(StandardCharsets.UTF_8);
            assertTrue(loader.saveBytes(key, content).isSuccess(), "预保存应成功");
            loader.close();
            loader.close();
            assertArrayEquals(content, loader.loadBytes(key).orElseThrow(),
                    "关闭后再次加载必须自动重连并读回原内容");
        } finally {
            if (loader != null) {
                loader.close();
            }
            server.stop();
        }
    }

    private static FtpServer startLocalServer(Path home) throws Exception {
        FtpConfig config = FtpConfig.builder()
                .host("127.0.0.1")
                .controlPort(0)
                .homeDirectory(home.toFile())
                .anonymousEnabled(false)
                .user("local-user", "local-pass")
                .passivePortRange(39200, 39300)
                .build();
        FtpServer server = new FtpServer(config);
        server.start();
        return server;
    }

    private static ConfigSaveLoadSetting localSetting(FtpServer server) {
        return ConfigSaveLoadSetting.builder()
                .endpoint("127.0.0.1:" + server.getPort())
                .basePath("/")
                .username("local-user")
                .password("local-pass")
                .connectTimeoutMillis(5_000)
                .readTimeoutMillis(5_000)
                .build();
    }

    /**
     * 解析 endpoint 为 host 与 port（与被测类同口径）。
     *
     * @param endpoint 端点字符串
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
            return new String[]{value, DEFAULT_PORT};
        }
        return new String[]{value.substring(0, colon), value.substring(colon + 1)};
    }
}
