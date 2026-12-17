package com.chua.dns.support;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.dns.DnsConfig;
import com.chua.common.support.network.dns.DnsRecord;
import com.chua.common.support.network.dns.DnsServerProvider;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.CNAMERecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.Flags;
import org.xbill.DNS.Header;
import org.xbill.DNS.MXRecord;
import org.xbill.DNS.Message;
import org.xbill.DNS.NSRecord;
import org.xbill.DNS.Name;
import org.xbill.DNS.OPTRecord;
import org.xbill.DNS.PTRRecord;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.SOARecord;
import org.xbill.DNS.SRVRecord;
import org.xbill.DNS.Section;
import org.xbill.DNS.TXTRecord;
import org.xbill.DNS.Type;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 dnsjava 的权威 DNS 服务端（UDP + TCP，内存 zone）。
 *
 * <p>同时实现两套契约，保证既能进通用服务端框架、又能被 DNS 门户按名取用：</p>
 * <ul>
 *   <li>{@link com.chua.common.support.network.server.Server}（经 {@link AbstractServer}）：
 *       {@code ServerBuilder} / {@code /dns} 协议可装配、可启停、可指标观测；</li>
 *   <li>{@link DnsServerProvider}（SPI 别名 {@code dnsjava}）：与 {@code simple} 同门户，
 *       scatter 等消费方只依赖门户，不直接依赖本类。</li>
 * </ul>
 *
 * <p>报文编解码、EDNS(0) OPT 回显、RD/AA/TC 标志、TCP 两字节长度前缀与记录 RDATA 编码
 * 全部由 dnsjava 完成；本类只维护内存记录表与监听线程。支持 A/AAAA/CNAME/NS/PTR/MX/TXT/SRV/SOA，
 * 未知类型按 NODATA 应答（不伪造 RDATA）。</p>
 *
 * <p>能力边界：<b>只做权威应答</b>，不做递归、不做上游转发、不做 AXFR/IXFR 与动态更新
 * （需要这些能力请直接用 dnsjava 的 {@code ZoneTransferIn} / {@code Update}，或在外层服务上做）；
 * DNSSEC 记录可按 TXT 之外的字符串登记，但本实现不做签名与验证。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi({DnsServerProvider.DNSJAVA, "dns"})
public class DnsServer extends AbstractServer implements DnsServerProvider {

    /**
     * 协议名（ServerSetting.protocol / SPI 名）
     */
    private static final String PROTOCOL = "dns";

    /**
     * 标准 DNS 端口
     */
    private static final int DEFAULT_PORT = 53;

    /**
     * 默认 TTL（秒）
     */
    private static final int DEFAULT_TTL = 30;

    /**
     * 无 EDNS 时 UDP 应答上限（RFC 1035）
     */
    private static final int UDP_PAYLOAD_CLASSIC = 512;

    /**
     * 有 EDNS 时的应答上限（保守值，避免 IP 分片）
     */
    private static final int UDP_PAYLOAD_EDNS = 1232;

    /**
     * 记录表：name -> (TYPE -> records)，name 统一归一化为小写且不带结尾点
     */
    private final Map<String, Map<String, List<DnsRecord>>> store = new ConcurrentHashMap<>();

    /**
     * 活跃 TCP 连接（停止时统一关闭以解除读阻塞）
     */
    private final List<Socket> tcpConnections = new CopyOnWriteArrayList<>();

    /**
     * SOA 序列号来源
     */
    private final AtomicLong soaSerial = new AtomicLong(System.currentTimeMillis() / 1000L);

    private volatile DnsConfig config = DnsConfig.builder().build();
    private volatile DatagramSocket udpSocket;
    private volatile ServerSocket tcpSocket;
    private volatile ExecutorService workers;
    private volatile boolean accepting;
    private volatile Thread udpThread;
    private volatile Thread tcpThread;

    /**
     * 默认构造：0.0.0.0:53（SPI 无参实例化入口）。
     */
    public DnsServer() {
        this(defaultSetting());
    }

    /**
     * 按通用服务端配置构造（{@code ServerBuilder} / {@code getNewExtension("dns", setting)} 入口）。
     *
     * @param setting 服务端配置，host 与 port 生效
     */
    public DnsServer(ServerSetting setting) {
        super(setting == null ? defaultSetting() : setting);
    }

    private static ServerSetting defaultSetting() {
        return ServerSetting.builder()
                .protocol(PROTOCOL)
                .host("0.0.0.0")
                .port(DEFAULT_PORT)
                .build();
    }

    @Override
    public ProtocolType getProtocolType() {
        return ProtocolType.DNS;
    }

    // ------------------------------------------------------------------
    // DnsServerProvider
    // ------------------------------------------------------------------

    @Override
    public DnsServerProvider config(DnsConfig config) {
        if (config != null) {
            this.config = config;
        }
        return this;
    }

    @Override
    public DnsServerProvider port(int port) {
        // 0 表示由系统分配（门户约定，仅建议测试使用），负值忽略
        if (!isRunning() && port >= 0) {
            setting.setPort(port);
        }
        return this;
    }

    @Override
    public DnsServerProvider bindHost(String host) {
        if (!isRunning() && host != null && !host.trim().isEmpty()) {
            setting.setHost(host.trim());
        }
        return this;
    }

    @Override
    public synchronized DnsServerProvider addRecord(DnsRecord record) {
        if (record == null || isBlank(record.getName()) || isBlank(record.getType())) {
            return this;
        }
        String name = normalizeName(record.getName());
        String type = record.getType().trim().toUpperCase(Locale.ROOT);
        Map<String, List<DnsRecord>> byType = store.computeIfAbsent(name, key -> new ConcurrentHashMap<>());
        List<DnsRecord> records = byType.computeIfAbsent(type, key -> new CopyOnWriteArrayList<>());
        String content = record.getContent() == null ? "" : record.getContent().trim();
        for (DnsRecord exists : records) {
            if (content.equals(exists.getContent() == null ? "" : exists.getContent().trim())) {
                return this;
            }
        }
        records.add(copyOf(record, name, type, content));
        return this;
    }

    @Override
    public synchronized DnsServerProvider removeRecord(String name, String type) {
        if (isBlank(name)) {
            return this;
        }
        String key = normalizeName(name);
        if (isBlank(type)) {
            store.remove(key);
            return this;
        }
        Map<String, List<DnsRecord>> byType = store.get(key);
        if (byType == null) {
            return this;
        }
        byType.remove(type.trim().toUpperCase(Locale.ROOT));
        if (byType.isEmpty()) {
            store.remove(key);
        }
        return this;
    }

    @Override
    public synchronized DnsServerProvider removeRecord(DnsRecord record) {
        if (record == null || isBlank(record.getName()) || isBlank(record.getType())) {
            return this;
        }
        String key = normalizeName(record.getName());
        String type = record.getType().trim().toUpperCase(Locale.ROOT);
        String content = record.getContent() == null ? null : record.getContent().trim();
        Map<String, List<DnsRecord>> byType = store.get(key);
        if (byType == null) {
            return this;
        }
        List<DnsRecord> records = byType.get(type);
        if (records == null) {
            return this;
        }
        if (content == null) {
            return removeRecord(key, type);
        }
        records.removeIf(item -> content.equals(item.getContent() == null ? "" : item.getContent().trim()));
        if (records.isEmpty()) {
            byType.remove(type);
        }
        if (byType.isEmpty()) {
            store.remove(key);
        }
        return this;
    }

    @Override
    public List<DnsRecord> listRecords() {
        List<DnsRecord> all = new ArrayList<>();
        for (Map<String, List<DnsRecord>> byType : store.values()) {
            for (List<DnsRecord> records : byType.values()) {
                all.addAll(records);
            }
        }
        return Collections.unmodifiableList(all);
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    @Override
    protected void doStart() {
        String host = isBlank(setting.getHost()) ? "0.0.0.0" : setting.getHost().trim();
        // port=0 表示由系统分配（测试常用），负值回落标准端口
        int port = setting.getPort() < 0 ? DEFAULT_PORT : setting.getPort();
        DatagramSocket udp = null;
        ServerSocket tcp = null;
        try {
            udp = new DatagramSocket(null);
            udp.setReuseAddress(true);
            udp.bind(new InetSocketAddress(host, port));
            int actualPort = udp.getLocalPort();

            tcp = new ServerSocket();
            tcp.setReuseAddress(true);
            tcp.bind(new InetSocketAddress(host, actualPort), 128);

            this.workers = Executors.newFixedThreadPool(workerThreads(), runnable -> {
                Thread thread = new Thread(runnable, "dns-worker");
                thread.setDaemon(true);
                return thread;
            });
            this.udpSocket = udp;
            this.tcpSocket = tcp;
            setting.setPort(actualPort);
            this.accepting = true;

            this.udpThread = startDaemon("dns-udp-" + actualPort, this::udpLoop);
            this.tcpThread = startDaemon("dns-tcp-" + actualPort, this::tcpLoop);
            log.info("[dns] 权威服务端已启动 {}:{}（UDP+TCP，记录 {} 条）", host, actualPort, listRecords().size());
        } catch (IOException e) {
            closeQuietly(udp);
            closeQuietly(tcp);
            this.udpSocket = null;
            this.tcpSocket = null;
            this.accepting = false;
            throw new IllegalStateException("DNS 服务端绑定失败: " + host + ":" + port + " - " + e.getMessage(), e);
        }
    }

    @Override
    protected void doStopAccepting() {
        accepting = false;
        closeQuietly(udpSocket);
        closeQuietly(tcpSocket);
    }

    @Override
    protected void doStop() {
        accepting = false;
        closeQuietly(udpSocket);
        closeQuietly(tcpSocket);
        udpSocket = null;
        tcpSocket = null;
        for (Socket socket : tcpConnections) {
            closeQuietly(socket);
        }
        tcpConnections.clear();
        ExecutorService pool = workers;
        workers = null;
        if (pool != null) {
            pool.shutdownNow();
        }
        udpThread = null;
        tcpThread = null;
    }

    private Thread startDaemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private int workerThreads() {
        int configured = setting.getWorkerThreads();
        return configured > 0 ? configured : Math.max(2, Runtime.getRuntime().availableProcessors());
    }

    // ------------------------------------------------------------------
    // 监听循环
    // ------------------------------------------------------------------

    private void udpLoop() {
        DatagramSocket socket = this.udpSocket;
        if (socket == null) {
            return;
        }
        while (accepting && !socket.isClosed()) {
            DatagramPacket packet = new DatagramPacket(new byte[65535], 65535);
            try {
                socket.receive(packet);
            } catch (SocketException e) {
                break;
            } catch (IOException e) {
                if (accepting) {
                    log.debug("[dns] UDP 收包失败: {}", e.getMessage());
                }
                continue;
            }
            try {
                byte[] response = handle(packet.getData(), packet.getLength(), true);
                if (response != null) {
                    socket.send(new DatagramPacket(response, response.length, packet.getSocketAddress()));
                }
            } catch (IOException e) {
                log.debug("[dns] UDP 应答失败: {}", e.getMessage());
            }
        }
    }

    private void tcpLoop() {
        ServerSocket socket = this.tcpSocket;
        if (socket == null) {
            return;
        }
        while (accepting && !socket.isClosed()) {
            Socket client;
            try {
                client = socket.accept();
            } catch (SocketException e) {
                break;
            } catch (IOException e) {
                if (accepting) {
                    log.debug("[dns] TCP accept 失败: {}", e.getMessage());
                }
                continue;
            }
            tcpConnections.add(client);
            ExecutorService pool = this.workers;
            if (pool == null) {
                closeQuietly(client);
                tcpConnections.remove(client);
                return;
            }
            try {
                pool.execute(() -> serveTcp(client));
            } catch (RejectedExecutionException e) {
                closeQuietly(client);
                tcpConnections.remove(client);
            }
        }
    }

    private void serveTcp(Socket client) {
        try {
            client.setSoTimeout(10_000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            while (accepting && !client.isClosed()) {
                int high = in.read();
                if (high < 0) {
                    break;
                }
                int low = in.read();
                if (low < 0) {
                    throw new EOFException("DNS over TCP 长度前缀不完整");
                }
                int length = (high << 8) | low;
                if (length <= 0) {
                    break;
                }
                byte[] data = readFully(in, length);
                byte[] response = handle(data, data.length, false);
                if (response == null) {
                    break;
                }
                out.write((response.length >> 8) & 0xFF);
                out.write(response.length & 0xFF);
                out.write(response);
                out.flush();
            }
        } catch (IOException e) {
            log.debug("[dns] TCP 会话结束: {}", e.getMessage());
        } finally {
            tcpConnections.remove(client);
            closeQuietly(client);
        }
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(data, offset, length - offset);
            if (read < 0) {
                throw new EOFException("DNS over TCP 报文体不完整");
            }
            offset += read;
        }
        return data;
    }

    // ------------------------------------------------------------------
    // 报文处理
    // ------------------------------------------------------------------

    /**
     * 处理一条请求报文，返回应答报文；无法解析时返回 null（丢弃）。
     *
     * @param data   报文字节
     * @param length 有效长度
     * @param udp    是否 UDP（决定截断阈值）
     * @return 应答字节；不响应时为 null
     */
    private byte[] handle(byte[] data, int length, boolean udp) {
        Message query;
        try {
            query = new Message(ByteBuffer.wrap(data, 0, length));
        } catch (IOException | RuntimeException e) {
            log.debug("[dns] 报文解析失败（长度 {}）: {}", length, e.getMessage());
            return null;
        }
        Header queryHeader = query.getHeader();
        if (queryHeader.getCount(Section.QUESTION) != 1) {
            return headerOnly(queryHeader, Rcode.FORMERR, false);
        }
        Record question = query.getQuestion();
        if (question == null) {
            return headerOnly(queryHeader, Rcode.FORMERR, false);
        }

        Message response = new Message(queryHeader.getID());
        Header header = response.getHeader();
        header.setFlag(Flags.QR);
        header.setFlag(Flags.AA);
        if (queryHeader.getFlag(Flags.RD)) {
            header.setFlag(Flags.RD);
        }
        response.addRecord(question, Section.QUESTION);

        int payloadLimit = UDP_PAYLOAD_CLASSIC;
        OPTRecord queryOpt = query.getOPT();
        if (queryOpt != null) {
            payloadLimit = Math.min(UDP_PAYLOAD_EDNS, Math.max(UDP_PAYLOAD_CLASSIC, queryOpt.getPayloadSize()));
            response.addRecord(new OPTRecord(payloadLimit, 0, 0, 0), Section.ADDITIONAL);
        }

        String qname = normalizeName(question.getName().toString(true));
        int qtype = question.getType();
        List<Record> answers = answers(question.getName(), qname, qtype);
        if (!answers.isEmpty()) {
            for (Record answer : answers) {
                response.addRecord(answer, Section.ANSWER);
            }
        } else if (!containsName(qname)) {
            header.setRcode(Rcode.NXDOMAIN);
        }

        byte[] wire;
        try {
            wire = response.toWire();
        } catch (RuntimeException e) {
            log.debug("[dns] 应答编码失败: {}", e.getMessage());
            return headerOnly(queryHeader, Rcode.SERVFAIL, false, question);
        }
        if (udp && wire.length > payloadLimit) {
            return headerOnly(queryHeader, Rcode.NOERROR, true, question);
        }
        return wire;
    }

    private List<Record> answers(Name qname, String normalizedName, int qtype) {
        List<Record> answers = new ArrayList<>();
        Map<String, List<DnsRecord>> byType = store.get(normalizedName);
        if (byType == null) {
            return synthesizeSoa(normalizedName, qtype);
        }
        appendAnswers(answers, qname, byType, qtype);
        if (answers.isEmpty() && qtype == Type.ANY) {
            for (List<DnsRecord> records : byType.values()) {
                appendAnswers(answers, qname, Map.of("*", records), Type.ANY);
            }
        }
        if (answers.isEmpty()) {
            answers.addAll(synthesizeSoa(normalizedName, qtype));
        }
        return answers;
    }

    private void appendAnswers(List<Record> answers, Name owner, Map<String, List<DnsRecord>> byType, int qtype) {
        String typeName = Type.string(qtype);
        List<DnsRecord> records = byType.get(typeName);
        if (records == null && qtype == Type.ANY) {
            for (List<DnsRecord> any : byType.values()) {
                for (DnsRecord record : any) {
                    Record converted = toDnsRecord(owner, record);
                    if (converted != null) {
                        answers.add(converted);
                    }
                }
            }
            return;
        }
        if (records == null) {
            return;
        }
        for (DnsRecord record : records) {
            Record converted = toDnsRecord(owner, record);
            if (converted != null) {
                answers.add(converted);
            }
        }
    }

    /**
     * zone 顶点 SOA 合成：宿主没登记 SOA 时也能回答 SOA 查询（dig / 负缓存依赖它）。
     */
    private List<Record> synthesizeSoa(String normalizedName, int qtype) {
        if (qtype != Type.SOA) {
            return Collections.emptyList();
        }
        String zone = isBlank(config.getZoneName()) ? normalizedName : normalizeName(config.getZoneName());
        if (!zone.equals(normalizedName)) {
            return Collections.emptyList();
        }
        try {
            Name owner = Name.fromString(absolute(zone));
            Name mname = Name.fromString(absolute("ns." + zone));
            Name rname = Name.fromString(absolute("hostmaster." + zone));
            long serial = soaSerial.get();
            Record soa = new SOARecord(owner, DClass.IN, DEFAULT_TTL, mname, rname,
                    serial, 3600L, 600L, 86400L, 60L);
            return Collections.singletonList(soa);
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    private boolean containsName(String normalizedName) {
        return store.containsKey(normalizedName);
    }

    private byte[] headerOnly(Header queryHeader, int rcode, boolean truncated, Record... question) {
        Message message = new Message(queryHeader.getID());
        Header header = message.getHeader();
        header.setFlag(Flags.QR);
        header.setFlag(Flags.AA);
        if (queryHeader.getFlag(Flags.RD)) {
            header.setFlag(Flags.RD);
        }
        if (truncated) {
            header.setFlag(Flags.TC);
        }
        header.setRcode(rcode);
        for (Record record : question) {
            if (record != null) {
                message.addRecord(record, Section.QUESTION);
            }
        }
        try {
            return message.toWire();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 记录转换
    // ------------------------------------------------------------------

    private Record toDnsRecord(Name owner, DnsRecord record) {
        String content = record.getContent() == null ? "" : record.getContent().trim();
        if (content.isEmpty()) {
            return null;
        }
        long ttl = record.getTtl() > 0 ? record.getTtl() : DEFAULT_TTL;
        int type = Type.value(record.getType().trim().toUpperCase(Locale.ROOT));
        try {
            switch (type) {
                case Type.A:
                    InetAddress ipv4 = InetAddress.getByName(content);
                    return new ARecord(owner, DClass.IN, ttl, ipv4);
                case Type.AAAA:
                    InetAddress ipv6 = InetAddress.getByName(content);
                    return new AAAARecord(owner, DClass.IN, ttl, ipv6);
                case Type.CNAME:
                    return new CNAMERecord(owner, DClass.IN, ttl, Name.fromString(absolute(content)));
                case Type.NS:
                    return new NSRecord(owner, DClass.IN, ttl, Name.fromString(absolute(content)));
                case Type.PTR:
                    return new PTRRecord(owner, DClass.IN, ttl, Name.fromString(absolute(content)));
                case Type.MX:
                    return buildMx(owner, ttl, record, content);
                case Type.TXT:
                    return new TXTRecord(owner, DClass.IN, ttl, chunk(content));
                case Type.SRV:
                    return buildSrv(owner, ttl, content);
                case Type.SOA:
                    return buildSoa(owner, ttl, content);
                default:
                    log.debug("[dns] 未支持的记录类型已跳过: {}/{}", record.getName(), record.getType());
                    return null;
            }
        } catch (Exception e) {
            log.debug("[dns] 记录转 RDATA 失败 {}/{}/{}: {}", record.getName(), record.getType(), content, e.getMessage());
            return null;
        }
    }

    private Record buildMx(Name owner, long ttl, DnsRecord record, String content) throws IOException {
        String[] fields = content.split("\\s+");
        int priority = record.getPriority() == null ? 10 : record.getPriority();
        String target = content;
        if (fields.length >= 2 && fields[0].matches("\\d+")) {
            priority = Integer.parseInt(fields[0]);
            target = fields[1];
        }
        return new MXRecord(owner, DClass.IN, ttl, priority, Name.fromString(absolute(target)));
    }

    private Record buildSrv(Name owner, long ttl, String content) throws IOException {
        String[] fields = content.split("\\s+");
        if (fields.length < 4) {
            log.debug("[dns] SRV 记录格式非法（应为 priority weight port target）: {}", content);
            return null;
        }
        return new SRVRecord(owner, DClass.IN, ttl,
                Integer.parseInt(fields[0]), Integer.parseInt(fields[1]), Integer.parseInt(fields[2]),
                Name.fromString(absolute(fields[3])));
    }

    private Record buildSoa(Name owner, long ttl, String content) throws IOException {
        String[] fields = content.split("\\s+");
        if (fields.length < 7) {
            log.debug("[dns] SOA 记录格式非法（应为 mname rname serial refresh retry expire minimum）: {}", content);
            return null;
        }
        return new SOARecord(owner, DClass.IN, ttl,
                Name.fromString(absolute(fields[0])), Name.fromString(absolute(fields[1])),
                Long.parseLong(fields[2]), Long.parseLong(fields[3]), Long.parseLong(fields[4]),
                Long.parseLong(fields[5]), Long.parseLong(fields[6]));
    }

    /**
     * TXT 单字符串上限 255 字节，超长按 UTF-8 边界切分为多个 character-string。
     */
    private static List<String> chunk(String content) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int bytes = 0;
        int index = 0;
        while (index < content.length()) {
            int codePoint = content.codePointAt(index);
            String text = new String(Character.toChars(codePoint));
            int size = text.getBytes(StandardCharsets.UTF_8).length;
            if (bytes + size > 255 && current.length() > 0) {
                chunks.add(current.toString());
                current.setLength(0);
                bytes = 0;
            }
            current.appendCodePoint(codePoint);
            bytes += size;
            index += Character.charCount(codePoint);
        }
        if (current.length() > 0 || chunks.isEmpty()) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private static DnsRecord copyOf(DnsRecord record, String name, String type, String content) {
        return DnsRecord.builder()
                .name(name)
                .type(type)
                .content(content)
                .ttl(record.getTtl())
                .priority(record.getPriority())
                .proxied(record.isProxied())
                .id(record.getId())
                .build();
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static String normalizeName(String name) {
        if (name == null) {
            return "";
        }
        String normalized = name.trim();
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.toLowerCase(Locale.ROOT);
    }

    private static String absolute(String name) {
        return name.endsWith(".") ? name : name + ".";
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
            // 关闭失败不影响主流程
        }
    }

    /**
     * 当前内存记录表快照（调试/验收用）。
     *
     * @return name -> type -> 记录内容
     */
    public Map<String, Map<String, List<DnsRecord>>> storeSnapshot() {
        Map<String, Map<String, List<DnsRecord>>> snapshot = new LinkedHashMap<>();
        store.forEach((name, byType) -> {
            Map<String, List<DnsRecord>> copy = new LinkedHashMap<>();
            byType.forEach((type, records) -> copy.put(type, new ArrayList<>(records)));
            snapshot.put(name, copy);
        });
        return snapshot;
    }
}
