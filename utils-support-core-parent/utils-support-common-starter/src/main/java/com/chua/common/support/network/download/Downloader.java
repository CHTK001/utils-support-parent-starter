package com.chua.common.support.network.download;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.download.extractor.Extractor;
import com.chua.common.support.network.download.extractor.ExtractorFactory;
import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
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

    // ===== 执行下载 =====

    /**
     * 执行下载任务。
     *
     * @return 下载结果
     * @throws DownloadException 下载失败
     * @throws IOException       文件系统操作失败
     */
    public DownloadResult execute() throws DownloadException, IOException {
        validate();

        String resolvedFilename = DownloadUtils.resolveFilename(url, filename);
        Path resolvedTargetDir = targetDir != null ? targetDir : Path.of(".");
        Path targetFile = resolvedTargetDir.resolve(resolvedFilename);

        // 构建下载配置
        var config = DownloadConfig.builder()
                .url(url)
                .targetDir(resolvedTargetDir)
                .filename(resolvedFilename)
                .expectedMd5(expectedMd5)
                .concurrency(concurrency)
                .maxSpeed(maxSpeed)
                .proxy(proxy)
                .autoExtract(autoExtract)
                .extractTo(extractTo)
                .skipMd5Check(skipMd5Check)
                .forceDownload(forceDownload)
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
