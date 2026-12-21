package com.chua.common.support.network.download;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.accelerate.AcceleratePortal;
import com.chua.common.support.network.ip.pool.IpPool;
import com.chua.common.support.network.download.extractor.Extractor;
import com.chua.common.support.network.download.extractor.ExtractorFactory;
import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.StringUtils;
import java.util.function.BooleanSupplier;

/**
 * 通用文件下载器 — 链式 API，支持并发分片、断点续传、MD5 校验、限速、代理、自动解压。
 *
 * <h3>用法示例</h3>
 * <pre>
 * // 基础用法
 * Downloader.create()
 *     .url("https://example.com/file.zip")
 *     .target(Path.of("/tmp/downloads"))
 *     .expectedMd5("abc123")
 *     .autoExtract(true)
 *     .execute();
 *
 * // 高级用法：并发分片 + 限速 + 代理
 * Downloader.create()
 *     .url("https://example.com/large-file.tar.gz")
 *     .target(Path.of("/tmp/downloads"))
 *     .concurrency(4)
 *     .maxSpeed(1024 * 1024)
 *     .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("proxy host", 8080)))
 *     .autoExtract(true)
 *     .extractTo(Path.of("/tmp/extracted"))
 *     .execute();
 *
 * // 使用 aria2c 协议
 * Downloader.create()
 *     .url("https://example.com/large-file.zip")
 *     .target(Path.of("/tmp/downloads"))
 *     .protocol(DownloadProtocol.ARIA2)
 *     .execute();
 *
 * // 经加速节点下载（GitHub 资产；节点失败自动回落候选地址）
 * Downloader.create()
 *     .url("https://github.com/o/r/releases/download/v1/a.zip")
 *     .target(Path.of("/tmp/downloads"))
 *     .accelerate("gh-proxy")
 *     .execute();
 * </pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class Downloader {

    // ===== 链式配置字段 =====
    /**
     * 下载地址
     */
    private String url;
    /**
     * 目标下载目录
     */
    private Path targetDir;
    /**
     * 显式文件名
     */
    private String filename;
    /**
     * 期望的 MD5 校验值
     */
    private String expectedMd5;
    /**
     * 并发下载线程数
     */
    private int concurrency = 1;
    /**
     * 限速字节/秒
     */
    private long maxSpeed = 0;
    /**
     * HTTP 代理
     */
    private Proxy proxy;
    /**
     * IP 代理池（可为 null；未显式设置 proxy 时按请求借还）
     */
    private IpPool ipPool;
    /**
     * 下载完成后自动解压
     */
    private boolean autoExtract = false;
    /**
     * 解压目标目录
     */
    private Path extractTo;
    /**
     * 是否跳过 MD5 校验
     */
    private boolean skipMd5Check = false;
    /**
     * 是否强制重新下载
     */
    private boolean forceDownload = false;
    /**
     * 是否显示进度条
     */
    private boolean showProgress = true;
    /**
     * 连接超时（毫秒）
     */
    private int connectTimeoutMs = 15_000;
    /**
     * 读取超时（毫秒）
     */
    private int readTimeoutMs = 60_000;
    /**
     * 自定义请求头
     */
    private Map<String, String> headers = Wraps.linkedMap();
    /**
     * 下载协议
     */
    private DownloadProtocol protocol = DownloadProtocol.DEFAULT;
    /**
     * 分片临时文件前缀
     */
    private String partPrefix = "";
    /**
     * 实时进度回调
     */
    private DownloadProgressListener progressListener;
    /**
     * 取消检查
     */
    private BooleanSupplier cancelCheck;
    /**
     * 加速器名；null 表示不加速，空串表示使用门户默认节点
     */
    private String accelerator;

    // ===== 构造 =====
    /**
     * 构造方法，创建 Downloader 实例。
     */
    private Downloader() {
    }

    /**
     * 创建 Downloader 实例。
     *
     * @return 新的 Downloader 实例
     */
    public static Downloader create() {
        return new Downloader();
    }

    // ===== 链式配置方法 =====

    /**
     * 设置下载地址。
     *
     * @param url 合法的 HTTP/HTTPS URL
     * @return 当前实例
     */
    public Downloader url(String url) {
        this.url = url;
        return this;
    }

    /**
     * 设置目标下载目录。
     *
     * @param targetDir 目标目录
     * @return 当前实例
     */
    public Downloader target(Path targetDir) {
        this.targetDir = targetDir;
        return this;
    }

    /**
     * 设置显式文件名。
     *
     * @param filename 期望的文件名
     * @return 当前实例
     */
    public Downloader filename(String filename) {
        this.filename = filename;
        return this;
    }

    /**
     * 设置期望的 MD5 值（null 则跳过校验）。
     *
     * @param md5 小写十六进制 MD5 字符串
     * @return 当前实例
     */
    public Downloader expectedMd5(String md5) {
        this.expectedMd5 = md5;
        return this;
    }

    /**
     * 设置并发下载线程数（默认 1，大于 1 时自动分片）。
     *
     * @param threads 线程数，必须 >= 1
     * @return 当前实例
     */
    public Downloader concurrency(int threads) {
        this.concurrency = Math.max(1, threads);
        return this;
    }

    /**
     * 设置下载限速（bytes/sec，0 = 不限速）。
     *
     * @param bytesPerSecond 限速字节/秒
     * @return 当前实例
     */
    public Downloader maxSpeed(long bytesPerSecond) {
        this.maxSpeed = bytesPerSecond;
        return this;
    }

    /**
     * 设置 HTTP 代理。
     *
     * @param proxy 代理对象
     * @return 当前实例
     */
    public Downloader proxy(Proxy proxy) {
        this.proxy = proxy;
        return this;
    }

    /**
     * 设置 IP 代理池（显式 proxy 优先；否则每个请求从池借出代理，结束按健康度归还）。
     *
     * @param ipPool IP 池，可为 null
     * @return 当前实例
     */
    public Downloader ipPool(IpPool ipPool) {
        this.ipPool = ipPool;
        return this;
    }

    /**
     * 下载完成后自动解压压缩包。
     *
     * @param autoExtract true 表示自动解压
     * @return 当前实例
     */
    public Downloader autoExtract(boolean autoExtract) {
        this.autoExtract = autoExtract;
        return this;
    }

    /**
     * 设置解压目标目录（默认与下载目录相同）。
     *
     * @param extractTo 解压目标目录
     * @return 当前实例
     */
    public Downloader extractTo(Path extractTo) {
        this.extractTo = extractTo;
        return this;
    }

    /**
     * 跳过 MD5 校验。
     *
     * @param skip true 表示跳过
     * @return 当前实例
     */
    public Downloader skipMd5Check(boolean skip) {
        this.skipMd5Check = skip;
        return this;
    }

    /**
     * 强制重新下载（忽略本地缓存文件）。
     *
     * @param force true 表示强制
     * @return 当前实例
     */
    public Downloader forceDownload(boolean force) {
        this.forceDownload = force;
        return this;
    }

    /**
     * 设置是否显示下载进度条（默认 true）。
     *
     * @param show true 显示进度条
     * @return 当前实例
     */
    public Downloader showProgress(boolean show) {
        this.showProgress = show;
        return this;
    }

    /**
     * 设置连接超时（毫秒）。
     *
     * @param ms 超时毫秒数
     * @return 当前实例
     */
    public Downloader connectTimeout(int ms) {
        this.connectTimeoutMs = ms;
        return this;
    }

    /**
     * 设置读取超时（毫秒）。
     *
     * @param ms 超时毫秒数
     * @return 当前实例
     */
    public Downloader readTimeout(int ms) {
        this.readTimeoutMs = ms;
        return this;
    }

    /**
     * 添加自定义 HTTP 请求头。
     *
     * @param name  请求头名称
     * @param value 请求头值
     * @return 当前实例
     */
    public Downloader header(String name, String value) {
        this.headers.put(name, value);
        return this;
    }

    /**
     * 设置下载协议。
     *
     * <ul>
     *   <li>{@link DownloadProtocol#DEFAULT} — 内置 HTTP/HTTPS（单线程/并发分片/断点续传）</li>
     *   <li>{@link DownloadProtocol#ARIA2} — 委托本机 aria2c</li>
     * </ul>
     *
     * @param protocol 下载协议
     * @return 当前实例
     */
    public Downloader protocol(DownloadProtocol protocol) {
        this.protocol = protocol;
        return this;
    }

    /**
     * 分片临时文件前缀（默认空；例如 temp_python_）。
     *
     * @param partPrefix 前缀
     * @return 当前实例
     */
    public Downloader partPrefix(String partPrefix) {
        this.partPrefix = partPrefix == null ? "" : partPrefix;
        return this;
    }

    /**
     * 实时进度回调。
     *
     * @param listener 回调
     * @return 当前实例
     */
    public Downloader progressListener(DownloadProgressListener listener) {
        this.progressListener = listener;
        return this;
    }

    /**
     * 取消检查（返回 true 时尽快停止）。
     *
     * @param cancelCheck 取消检查
     * @return 当前实例
     */
    public Downloader cancelCheck(BooleanSupplier cancelCheck) {
        this.cancelCheck = cancelCheck;
        return this;
    }

    /**
     * 使用加速门户的默认节点改写请求地址。
     *
     * <p>只对门户支持的地址生效（内置节点仅 GitHub 系），其余地址原样请求；
     * 下载失败时按门户候选链依次重试，末位回落原始地址。</p>
     *
     * @return 当前实例
     */
    public Downloader accelerate() {
        this.accelerator = "";
        return this;
    }

    /**
     * 使用指定加速节点改写请求地址。
     *
     * @param accelerator 加速器名（{@code gh-proxy} / {@code gh-proxy-org} / {@code ghfast} / {@code custom}）
     * @return 当前实例
     */
    public Downloader accelerate(String accelerator) {
        this.accelerator = accelerator == null ? "" : accelerator;
        return this;
    }

    // ===== 执行下载 =====

    /**
     * 执行下载任务。
     *
     * <p>配置了加速时按候选地址依次尝试，任一成功即返回；全部失败抛出最后一次异常。</p>
     *
     * @return 下载结果
     * @throws DownloadException 下载失败
     * @throws IOException       文件系统操作失败
     */
    public DownloadResult execute() throws DownloadException, IOException {
        validate();

        List<String> candidates = requestUrls();
        IOException lastError = null;
        for (int i = 0; i < candidates.size(); i++) {
            String requestUrl = candidates.get(i);
            try {
                return executeOnce(requestUrl);
            } catch (IOException ex) {
                lastError = ex;
                if (i + 1 < candidates.size()) {
                    log.warn("[Downloader] 请求失败，切换下一个地址重试: {} -> {}", requestUrl, ex.getMessage());
                }
            }
        }
        if (lastError instanceof DownloadException downloadException) {
            throw downloadException;
        }
        throw lastError != null ? lastError : new DownloadException("下载失败：无可用请求地址");
    }

    /**
     * 用给定请求地址执行一次下载（含 MD5 校验与自动解压）。
     *
     * @param requestUrl 实际请求地址（可能是加速地址）
     * @return 下载结果
     * @throws DownloadException 下载失败
     * @throws IOException       文件系统操作失败
     */
    private DownloadResult executeOnce(String requestUrl) throws DownloadException, IOException {
        String resolvedFilename = DownloadUtils.resolveFilename(url, filename);
        Path resolvedTargetDir = targetDir != null ? targetDir : Path.of(".");
        Path targetFile = resolvedTargetDir.resolve(resolvedFilename);

        // 缓存命中必须在获取 DownloadService、HEAD 和网络下载之前返回。
        // 有分片临时文件时不命中，避免把未完成任务误当成完整文件。
        boolean localMd5Mismatch = false;
        if (!forceDownload && !skipMd5Check && StringUtils.isNotBlank(expectedMd5)
                && Files.isRegularFile(targetFile) && !hasDownloadParts(targetFile)) {
            if (DownloadUtils.matchesMd5(targetFile, expectedMd5)) {
                log.info("[Downloader] 本地文件 MD5 匹配，跳过下载: {}", targetFile);
                return DownloadResult.builder()
                        .success(true)
                        .file(targetFile)
                        .skipped(true)
                        .reason("md5_match")
                        .md5(expectedMd5.trim())
                        .build();
            }
            // 让下游实现跳过自己的缓存命中分支，避免再次计算同一个错误文件的 MD5。
            localMd5Mismatch = true;
        }

        // 构建下载配置
        var config = DownloadConfig.builder()
                .url(requestUrl)
                .targetDir(resolvedTargetDir)
                .filename(resolvedFilename)
                .expectedMd5(expectedMd5)
                .concurrency(concurrency)
                .maxSpeed(maxSpeed)
                .proxy(proxy)
                .ipPool(ipPool)
                .autoExtract(autoExtract)
                .extractTo(extractTo)
                .skipMd5Check(skipMd5Check)
                .forceDownload(forceDownload || localMd5Mismatch)
                .showProgress(showProgress)
                .connectTimeoutMs(connectTimeoutMs)
                .readTimeoutMs(readTimeoutMs)
                .headers(headers)
                .resumeOffset(0)
                .partPrefix(partPrefix)
                .progressListener(progressListener)
                .cancelCheck(cancelCheck)
                .build();

        // 获取协议实现
        String serviceKey = protocol == DownloadProtocol.ARIA2 ? "aria2" : "default";
        var service = ServiceProvider.of(DownloadService.class).getExtension(serviceKey);
        if (service == null) {
            throw new DownloadException("未找到下载服务实现: " + serviceKey);
        }

        // 执行下载
        DownloadResult result = service.execute(config);

        // MD5 校验（aria2c 内部已校验，若非 force 且文件存在则跳过重复校验）
        if (!skipMd5Check && StringUtils.isNotBlank(expectedMd5) && !result.isSkipped()) {
            String actualMd5 = DownloadUtils.computeMd5(targetFile);
            if (!expectedMd5.equalsIgnoreCase(actualMd5)) {
                Files.deleteIfExists(targetFile);
                throw new DownloadException("MD5 校验失败: expected=" + expectedMd5 + " actual=" + actualMd5);
            }
            log.info("[Downloader] MD5 校验通过: {}", actualMd5);
        }

        // 自动解压
        if (autoExtract && !result.isSkipped()) {
            Path dest = extractTo != null ? extractTo : resolvedTargetDir;
            Files.createDirectories(dest);
            Extractor extractor = ExtractorFactory.getExtractor(targetFile.toString());
            if (extractor != null) {
                log.info("[Downloader] 自动解压: {} -> {}", targetFile.getFileName(), dest);
                extractor.extract(targetFile.toFile(), dest.toFile());
            } else {
                log.warn("[Downloader] 不支持的压缩格式，跳过解压: {}", targetFile.getFileName());
            }
        }

        return result;
    }

    /**
     * 判断目标文件旁是否存在当前下载任务的临时分片/动态块文件。
     *
     * @param targetFile 目标文件
     * @return true 表示存在下载中间态
     */
    private boolean hasDownloadParts(Path targetFile) {
        String prefix = partPrefix + targetFile.getFileName() + ".part";
        Path dir = targetFile.toAbsolutePath().getParent();
        if (dir == null) {
            return false;
        }
        try (var stream = Files.newDirectoryStream(dir)) {
            for (Path path : stream) {
                if (path.getFileName().toString().startsWith(prefix)) {
                    return true;
                }
            }
        } catch (IOException e) {
            log.debug("[Downloader] 检查下载临时文件失败，继续交给下载服务判断: {}", e.getMessage());
        }
        return false;
    }

    /**
     * 请求地址候选链：未配置加速时只有原始地址；配置后为
     * 「指定节点 → 门户候选链 → 原始地址」，去重保序。
     *
     * @return 候选地址列表
     */
    private List<String> requestUrls() {
        if (accelerator == null) {
            return List.of(url);
        }
        List<String> candidates = new ArrayList<>();
        String preferred = AcceleratePortal.accelerate(url, accelerator);
        if (StringUtils.isNotBlank(preferred) && !preferred.equals(url)) {
            candidates.add(preferred);
        }
        for (String candidate : AcceleratePortal.candidates(url)) {
            if (StringUtils.isNotBlank(candidate) && !candidates.contains(candidate)) {
                candidates.add(candidate);
            }
        }
        if (!candidates.contains(url)) {
            candidates.add(url);
        }
        return candidates;
    }

    // ======================== 内部方法 ========================

    /**
     * 校验必填参数。
     *
     * @throws DownloadException 当 URL 为空时
     */
    private void validate() throws DownloadException {
        if (StringUtils.isBlank(url)) {
            throw new DownloadException("URL 不能为空");
        }
        if (targetDir == null) {
            targetDir = Path.of(".");
        }
    }

    // ===== 结果 & 异常 =====
}
