package com.chua.common.support.network.ntp;

import com.chua.common.support.network.client.Client;
import lombok.Getter;
import lombok.ToString;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

/**
 * NTP/SNTP 客户端（RFC 2030）。
 *
 * <p>向 NTP 服务端发送一次 48 字节查询，依据四个时刻计算本机时钟偏移与网络往返时延：</p>
 * <pre>
 * t0 = 客户端发出时刻；t1 = 服务端收到时刻；
 * t2 = 服务端发出时刻；t3 = 客户端收到时刻
 * offset = ((t1 - t0) + (t2 - t3)) / 2   —— 服务端时钟相对本机的偏移
 * delay  = (t3 - t0) - (t2 - t1)         —— 网络往返时延
 * </pre>
 *
 * <p>带守卫的校准：按 {@link NtpConfig#getMaxOffsetMillis()}（默认 1000ms，≤0 表示不限制）
 * 判定偏移是否可接受——超出阈值时结果 {@link NtpResult#isRefused()} 为 true（拒绝校准，
 * 只随结果返回实际偏移供诊断）；调用方用 {@link #sync(String)} 统一走这道门禁。</p>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * try (NtpClient client = new NtpClient()) {
 *     NtpClient.NtpResult result = client.sync("ntp.aliyun.com");
 *     if (result.isRefused()) {
 *         System.out.println("拒绝校准：" + result.getReason());
 *     } else {
 *         System.out.println("offset=" + result.getOffsetMillis() + "ms, rtt=" + result.getDelayMillis() + "ms");
 *     }
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class NtpClient implements Client {

    private final NtpConfig config;

    /**
     * 使用默认配置构造客户端。
     */
    public NtpClient() {
        this(NtpConfig.builder().build());
    }

    /**
     * 构造客户端。
     *
     * @param config NTP 配置，不允许为 null
     */
    public NtpClient(NtpConfig config) {
        this.config = config == null ? NtpConfig.builder().build() : config;
    }

    /**
     * 查询默认 NTP 服务端（使用 {@link NtpConfig#getPossibleServers()} 依次尝试，默认端口 123）。
     *
     * <p>内置默认列表见 {@link NtpConfig#DEFAULT_SERVERS}；某台不可达或响应非法时自动换下一台，
     * 全部失败才抛异常（异常信息里列出每台的失败原因，便于定位网络出口问题）。</p>
     *
     * @return 查询结果
     * @throws IOException 全部候选都失败
     */
    public NtpResult query() throws IOException {
        int port = config.getPort() > 0 ? config.getPort() : 123;
        List<String> candidates = config.getPossibleServers();
        List<String> failures = new ArrayList<>(candidates.size());
        IOException last = null;
        for (String host : candidates) {
            try {
                return query(host, port);
            } catch (IOException e) {
                last = e;
                failures.add(host + " → " + e.getMessage());
            }
        }
        throw new IOException("NTP 查询失败，已尝试 " + candidates.size() + " 个服务端: "
                + String.join("; ", failures), last);
    }

    /**
     * 查询默认 NTP 服务端并返回带守卫判定的结果。
     *
     * @return 带阈值判定与可读原因的查询结果
     * @throws IOException 全部候选都失败
     */
    public NtpResult sync() throws IOException {
        return query();
    }

    /**
     * 查询并仅返回本机时钟偏移（毫秒），服务端走默认候选列表。
     *
     * @return 时钟偏移毫秒（服务端时间减本机时间；正数表示本机落后）
     * @throws IOException 全部候选都失败
     */
    public long queryOffset() throws IOException {
        return query().getOffsetMillis();
    }

    /**
     * 查询指定 NTP 服务器（使用配置端口，默认 123）。
     *
     * @param host 服务器地址，不允许为 null
     * @return 查询结果
     * @throws IOException 网络异常或响应超时
     */
    public NtpResult query(String host) throws IOException {
        int port = config.getPort() > 0 ? config.getPort() : 123;
        return query(host, port);
    }

    /**
     * 查询指定 NTP 服务器与端口。
     *
     * @param host 服务器地址，不允许为 null
     * @param port 服务器端口（如标准 123 或服务端自定义端口）
     * @return 查询结果
     * @throws IOException 网络异常或响应超时
     */
    public NtpResult query(String host, int port) throws IOException {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout((int) Math.max(1, config.getTimeoutMillis()));
            long t0 = System.currentTimeMillis();
            NtpMessage request = new NtpMessage();
            request.setLeapIndicator(3);
            request.setVersion(config.getVersion());
            request.setMode(NtpMessage.MODE_CLIENT);
            request.setStratum(0);
            request.setPoll(4);
            request.setTransmitTimestamp(NtpMessage.toNtpTimestamp(t0));
            byte[] data = request.encode();
            socket.send(new DatagramPacket(data, data.length, new InetSocketAddress(host, port)));

            byte[] buffer = new byte[NtpMessage.LENGTH];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (SocketTimeoutException e) {
                throw new IOException("NTP 查询超时: " + host + ":" + port
                        + " (" + config.getTimeoutMillis() + "ms)");
            }
            long t3 = System.currentTimeMillis();
            if (packet.getLength() < NtpMessage.LENGTH) {
                throw new IOException("NTP 响应长度不足: " + packet.getLength());
            }
            NtpMessage response = NtpMessage.decode(buffer);
            if (response.getMode() != NtpMessage.MODE_SERVER) {
                throw new IOException("NTP 响应模式异常: " + response.getMode());
            }
            long t1 = NtpMessage.toEpochMillis(response.getReceiveTimestamp());
            long t2 = NtpMessage.toEpochMillis(response.getTransmitTimestamp());
            long offset = ((t1 - t0) + (t2 - t3)) / 2L;
            long delay = (t3 - t0) - (t2 - t1);
            NtpVerdict verdict = config.isOffsetAcceptable(offset) ? NtpVerdict.OK : NtpVerdict.OFFSET_EXCEEDED;
            return new NtpResult(offset, delay, t3 + offset, response, verdict, config.getMaxOffsetMillis());
        }
    }

    /**
     * 查询并返回带守卫判定的结果，默认端口 123。
     *
     * <p>语义等同 {@link #query(String)}：真实查询 + 偏移判定，超出阈值时
     * {@link NtpResult#isRefused()} 为 true（拒绝校准），不修改系统时钟。</p>
     *
     * @param host 服务器地址，不允许为 null
     * @return 带阈值判定与可读原因的查询结果
     * @throws IOException 网络异常或响应超时
     */
    public NtpResult sync(String host) throws IOException {
        return query(host);
    }

    /**
     * 查询并返回带守卫判定的结果，指定端口。
     *
     * <p>语义等同 {@link #query(String, int)}，见 {@link #sync(String)}。</p>
     *
     * @param host 服务器地址，不允许为 null
     * @param port 服务器端口
     * @return 带阈值判定与可读原因的查询结果
     * @throws IOException 网络异常或响应超时
     */
    public NtpResult sync(String host, int port) throws IOException {
        return query(host, port);
    }

    /**
     * 便捷判定：指定 NTP 服务器的偏移是否在可校准阈值内。
     *
     * @param host 服务器地址，不允许为 null
     * @return true = 阈值内（允许校准）；false = 超出阈值（拒绝校准）
     * @throws IOException 网络异常或响应超时
     */
    public boolean isSyncAllowed(String host) throws IOException {
        return sync(host).isSyncAllowed();
    }

    /**
     * 便捷判定：指定 NTP 服务器与端口的偏移是否在可校准阈值内。
     *
     * @param host 服务器地址，不允许为 null
     * @param port 服务器端口
     * @return true = 阈值内（允许校准）；false = 超出阈值（拒绝校准）
     * @throws IOException 网络异常或响应超时
     */
    public boolean isSyncAllowed(String host, int port) throws IOException {
        return sync(host, port).isSyncAllowed();
    }

    /**
     * 查询并仅返回本机时钟偏移（毫秒，正数表示本机落后）。
     *
     * @param host 服务器地址，不允许为 null
     * @return 时钟偏移毫秒（服务端时间减本机时间）
     * @throws IOException 网络异常或响应超时
     */
    public long queryOffset(String host) throws IOException {
        return query(host).getOffsetMillis();
    }

    @Override
    public void close() {
        // 无常驻资源，保持 AutoCloseable 语义便于 try-with-resources
    }

    /**
     * NTP 查询结果（带校准阈值判定）。
     */
    @Getter
    @ToString
    public static final class NtpResult {

        /**
         * 服务端时钟相对本机的偏移（毫秒；正数表示本机落后）
         */
        private final long offsetMillis;

        /**
         * 网络往返时延（毫秒）
         */
        private final long delayMillis;

        /**
         * 校准后的当前时间（服务端时间轴，毫秒）；
         * 仅当 {@link #isSyncAllowed()} 为 true 时可以作为已校准时间采用
         */
        private final long serverTimeMillis;

        /**
         * 原始响应报文
         */
        private final NtpMessage message;

        /**
         * 校准判定（OK = 允许；OFFSET_EXCEEDED = 超出阈值拒绝校准）
         */
        private final NtpVerdict verdict;

        /**
         * 本次生效的偏移阈值（毫秒，≤0 表示不限制）
         */
        private final long maxOffsetMillis;

        /**
         * 传统无阈值判定的结果（等价于阈值不限制，verdict 恒为 OK）。
         *
         * @param offsetMillis    时钟偏移（毫秒）
         * @param delayMillis     网络往返时延（毫秒）
         * @param serverTimeMillis 服务端时间轴（毫秒）
         * @param message         原始响应报文
         */
        public NtpResult(long offsetMillis, long delayMillis, long serverTimeMillis, NtpMessage message) {
            this(offsetMillis, delayMillis, serverTimeMillis, message, NtpVerdict.OK, 0L);
        }

        /**
         * 带偏移阈值判定的结果。
         *
         * @param offsetMillis     时钟偏移（毫秒）
         * @param delayMillis      网络往返时延（毫秒）
         * @param serverTimeMillis 服务端时间轴（毫秒）
         * @param message          原始响应报文
         * @param verdict          校准判定
         * @param maxOffsetMillis  本次生效的偏移阈值（≤0 表示不限制）
         */
        public NtpResult(long offsetMillis, long delayMillis, long serverTimeMillis, NtpMessage message,
                         NtpVerdict verdict, long maxOffsetMillis) {
            this.offsetMillis = offsetMillis;
            this.delayMillis = delayMillis;
            this.serverTimeMillis = serverTimeMillis;
            this.message = message;
            this.verdict = verdict == null ? NtpVerdict.OK : verdict;
            this.maxOffsetMillis = maxOffsetMillis;
        }

        /**
         * 是否拒绝校准（|offset| 超过阈值）。
         *
         * @return true = 拒绝校准，不得把 {@link #getServerTimeMillis()} 当作已采用值
         */
        public boolean isRefused() {
            return verdict != NtpVerdict.OK;
        }

        /**
         * 是否允许校准（偏移在阈值内或未配置阈值）。
         *
         * @return true = 允许采用服务端时间作为校准
         */
        public boolean isSyncAllowed() {
            return verdict == NtpVerdict.OK;
        }

        /**
         * 拒绝校准时的可读原因；允许校准为空串。
         *
         * @return 原因文本（含实际偏移与阈值，供诊断）
         */
        public String getReason() {
            return isRefused()
                    ? "NTP 偏移 " + offsetMillis + "ms 超过校准阈值 " + maxOffsetMillis + "ms，拒绝校准"
                    : "";
        }

        /**
         * 服务端层级。
         *
         * @return stratum
         */
        public int getStratum() {
            return message == null ? 0 : message.getStratum();
        }

        /**
         * 服务端参考时钟标识（ASCII 可读形式）。
         *
         * @return 标识文本
         */
        public String getReferenceId() {
            return message == null ? "" : message.referenceIdText();
        }
    }
}
