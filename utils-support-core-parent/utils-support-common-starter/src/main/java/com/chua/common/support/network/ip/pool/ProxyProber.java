package com.chua.common.support.network.ip.pool;

import com.chua.common.support.network.net.NetUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 代理可用性探测：对候选条目发起真实的转发请求，产出<b>逐条的校验结果</b>。
 *
 * <p>免费代理名单里绝大多数条目已经失效，直接入池会让 {@link IpPool#borrow()} 取到坏地址。
 * 本探测把候选条目并发地当作代理使用，逐条记录是否可用、耗时与失败原因。</p>
 *
 * <p><b>校验目标：</b>默认 {@value #DEFAULT_PROBE_URL}（国内可直连的连通性端点）。
 * 可通过 {@link #setProbeUrl(String)} 或系统属性 {@code -Dplugin.ip.pool.probe-url} 覆盖，
 * 例如改成 {@code https://www.google.com/search?q=s}——国内直连不通，
 * 只有当代理真能翻墙访问到它时才会判定为可用（更严格的校验口径）。</p>
 *
 * <p><b>校验方式：</b></p>
 * <ul>
 *   <li>{@code http://} 目标：发绝对式 GET，响应 2xx/3xx 即可用；</li>
 *   <li>{@code https://} 目标：发 CONNECT 建隧道，返回 200 即证明该代理能打通此站
 *       （只判可达性，不做 TLS 握手，与证书无关）；</li>
 *   <li>SOCKS5 条目暂不支持，直接判不可用。</li>
 * </ul>
 *
 * <p>失败语义：探测自身异常（网络、超时、对端 RST）一律按「不可用」并记录原因，
 * 绝不放行未验证条目。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see ProxyFetcherIpCollector
 * @see ProxyCheckReport
 */
@Slf4j
public class ProxyProber {

    /**
     * 默认校验地址：Google 搜索页。
     *
     * <p>国内直连不通，只有代理真能翻墙访问到它才算可用——这是最严格的「代理正常」口径。
     * 因为目标是 HTTPS，校验走 {@code CONNECT} 建隧道，返回 200 即判可用（不做 TLS 握手，
     * 与证书无关）。需要更宽松的国内口径时可配
     * {@code -Dplugin.ip.pool.probe-url=http://www.gstatic.com/generate_204}。</p>
     */
    public static final String DEFAULT_PROBE_URL = "https://www.google.com/search?q=s";

    /**
     * 系统属性：校验地址。
     */
    public static final String PROP_PROBE_URL = "plugin.ip.pool.probe-url";

    /**
     * 系统属性：单次校验超时（毫秒）。
     */
    public static final String PROP_PROBE_TIMEOUT = "plugin.ip.pool.probe-timeout-ms";

    /**
     * 系统属性：校验并发度。
     */
    public static final String PROP_PROBE_CONCURRENCY = "plugin.ip.pool.probe-concurrency";

    /**
     * 默认校验超时（毫秒）。
     */
    public static final int DEFAULT_TIMEOUT_MILLIS = 6_000;

    /**
     * 默认并发度。
     */
    public static final int DEFAULT_CONCURRENCY = 64;

    /**
     * 校验目标地址（可变，支持运行时切换）。
     */
    private volatile String probeUrl;

    /**
     * 校验目标主机（写入请求头 Host）。
     */
    private volatile String probeHost;

    /**
     * 是否为 HTTPS 目标（走 CONNECT 隧道判定）。
     */
    private volatile boolean httpsTarget;

    /**
     * HTTPS 目标端口。
     */
    private volatile int httpsPort;

    /**
     * 单次校验超时（毫秒）。
     */
    private final int timeoutMillis;

    /**
     * 并发度。
     */
    private final int concurrency;

    /**
     * 默认构造：读取系统属性。
     */
    public ProxyProber() {
        this(System.getProperty(PROP_PROBE_URL, DEFAULT_PROBE_URL),
                Integer.getInteger(PROP_PROBE_TIMEOUT, DEFAULT_TIMEOUT_MILLIS),
                Integer.getInteger(PROP_PROBE_CONCURRENCY, DEFAULT_CONCURRENCY));
    }

    /**
     * 全参构造。
     *
     * @param probeUrl      校验地址，空时回落 {@link #DEFAULT_PROBE_URL}
     * @param timeoutMillis 单次超时（毫秒），{@code <= 0} 回落默认
     * @param concurrency   并发度，{@code <= 0} 回落默认
     */
    public ProxyProber(String probeUrl, int timeoutMillis, int concurrency) {
        this.timeoutMillis = timeoutMillis > 0 ? timeoutMillis : DEFAULT_TIMEOUT_MILLIS;
        this.concurrency = concurrency > 0 ? concurrency : DEFAULT_CONCURRENCY;
        setProbeUrl(probeUrl);
    }

    /**
     * 切换校验地址（运行时生效，手动校验立即使用新地址）。
     *
     * @param url 校验地址，空时回落默认
     */
    public final void setProbeUrl(String url) {
        String value = url == null || url.isBlank() ? DEFAULT_PROBE_URL : url.trim();
        this.httpsTarget = value.regionMatches(true, 0, "https://", 0, 8);
        String rest = value.replaceFirst("^(https?|socks[45])?://", "");
        int slash = rest.indexOf('/');
        String authority = slash >= 0 ? rest.substring(0, slash) : rest;
        int colon = authority.lastIndexOf(':');
        this.probeHost = colon > 0 ? authority.substring(0, colon) : authority;
        this.httpsPort = colon > 0
                ? Integer.parseInt(authority.substring(colon + 1))
                : (httpsTarget ? 443 : 80);
        this.probeUrl = value;
    }

    /**
     * 当前校验地址。
     *
     * @return 校验地址
     */
    public String getProbeUrl() {
        return probeUrl;
    }

    /**
     * 单次校验超时（毫秒）。
     *
     * @return 超时毫秒数
     */
    public int getTimeoutMillis() {
        return timeoutMillis;
    }

    /**
     * 并发度。
     *
     * @return 并发度
     */
    public int getConcurrency() {
        return concurrency;
    }

    /**
     * 校验一批候选并返回<b>完整报告</b>（逐条结果 + 汇总）。
     *
     * @param candidates 候选条目
     * @return 校验报告，永不为 null
     */
    public ProxyCheckReport check(List<IpEntry> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return ProxyCheckReport.of(probeUrl, List.of(), 0L);
        }
        long start = System.currentTimeMillis();
        ExecutorService pool = new java.util.concurrent.ThreadPoolExecutor(
                Math.min(concurrency, candidates.size()), Math.min(concurrency, candidates.size()),
                0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "ip-pool-probe");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<ProxyCheck>> futures = new ArrayList<>(candidates.size());
            for (IpEntry entry : candidates) {
                futures.add(pool.submit(() -> checkOne(entry)));
            }
            List<ProxyCheck> checks = new ArrayList<>(candidates.size());
            for (int i = 0; i < candidates.size(); i++) {
                try {
                    checks.add(futures.get(i).get(timeoutMillis + 2_000L, TimeUnit.MILLISECONDS));
                } catch (ExecutionException e) {
                    checks.add(ProxyCheck.failed(candidates.get(i), timeoutMillis, "探测异常: " + e.getCause()));
                } catch (TimeoutException e) {
                    futures.get(i).cancel(true);
                    checks.add(ProxyCheck.failed(candidates.get(i), timeoutMillis, "探测超时（任务级）"));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    checks.add(ProxyCheck.failed(candidates.get(i), timeoutMillis, "探测被中断"));
                }
            }
            ProxyCheckReport report = ProxyCheckReport.of(probeUrl, checks, System.currentTimeMillis() - start);
            log.debug("[ip-pool] 校验完成：{}", report.summary());
            return report;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 兼容入口：只返回通过校验的条目（内部复用 {@link #check(List)}）。
     *
     * @param candidates 候选条目
     * @return 可用条目
     */
    public List<IpEntry> filter(List<IpEntry> candidates) {
        return check(candidates).usableEntries();
    }

    /**
     * 单条探测（只返回布尔，供简单调用方使用）。
     *
     * @param entry 候选条目
     * @return true 表示该代理能转发请求
     */
    public boolean probe(IpEntry entry) {
        return checkOne(entry).usable();
    }

    /**
     * 单条校验，产出完整结果。
     *
     * @param entry 候选条目
     * @return 校验结果
     */
    public ProxyCheck checkOne(IpEntry entry) {
        if (entry.isSocks5()) {
            return ProxyCheck.failed(entry, 0L, "SOCKS5 暂不支持校验（仅支持 HTTP 代理）");
        }
        long t0 = System.currentTimeMillis();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(entry.host(), entry.port()), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            if (httpsTarget) {
                out.write(("CONNECT " + probeHost + ":" + httpsPort + " HTTP/1.1\r\n"
                        + "Host: " + probeHost + ":" + httpsPort + "\r\n"
                        + "User-Agent: Mozilla/5.0 (compatible; proxy-probe)\r\n"
                        + "Proxy-Connection: keep-alive\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            } else {
                out.write(("GET " + probeUrl + " HTTP/1.1\r\n"
                        + "Host: " + probeHost + "\r\n"
                        + "User-Agent: Mozilla/5.0 (compatible; proxy-probe)\r\n"
                        + "Accept: */*\r\n"
                        + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            }
            out.flush();
            long connectMs = System.currentTimeMillis() - t0;
            String head = readHead(in);
            long totalMs = System.currentTimeMillis() - t0;
            if (head == null || head.isEmpty()) {
                return ProxyCheck.failed(entry, totalMs, "代理无响应（连接后立即关闭）");
            }
            String statusLine = firstLine(head);
            if (!NetUtils.isHttpSuccess(statusLine)) {
                return ProxyCheck.failed(entry, totalMs, "代理返回失败状态: " + statusLine);
            }
            if (httpsTarget && !NetUtils.isHttpOk(statusLine)) {
                return ProxyCheck.failed(entry, totalMs, "HTTPS 隧道未建立(期望 200): " + statusLine);
            }
            return ProxyCheck.ok(entry, connectMs, totalMs, statusLine);
        } catch (java.net.SocketTimeoutException e) {
            return ProxyCheck.failed(entry, System.currentTimeMillis() - t0, "读/连超时");
        } catch (Exception e) {
            return ProxyCheck.failed(entry, System.currentTimeMillis() - t0,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /**
     * 读取响应头（直到空行）。
     *
     * @param in 输入流
     * @return 响应头文本，读取失败返回 null
     */
    private static String readHead(InputStream in) {
        try {
            StringBuilder sb = new StringBuilder(128);
            int b;
            while ((b = in.read()) >= 0) {
                sb.append((char) b);
                int len = sb.length();
                if (len >= 4 && sb.charAt(len - 4) == '\r' && sb.charAt(len - 3) == '\n'
                        && sb.charAt(len - 2) == '\r' && sb.charAt(len - 1) == '\n') {
                    return sb.toString();
                }
                if (len > 8192) {
                    return sb.toString();
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 取第一行（状态行）。
     *
     * @param head 响应头
     * @return 状态行
     */
    private static String firstLine(String head) {
        int idx = head.indexOf('\r');
        return idx > 0 ? head.substring(0, idx) : head.trim();
    }

    /**
     * 判定响应状态行是否成功（2xx / 3xx）。
     *
     * @param statusLine 状态行文本
     * @return true 表示成功
     */
    static boolean isSuccess(String statusLine) {
        if (statusLine == null || !statusLine.startsWith("HTTP/")) {
            return false;
        }
        int sp = statusLine.indexOf(' ');
        if (sp < 0 || sp + 4 > statusLine.length()) {
            return false;
        }
        String code = statusLine.substring(sp + 1, sp + 4);
        return code.startsWith("2") || code.startsWith("3");
    }
}
