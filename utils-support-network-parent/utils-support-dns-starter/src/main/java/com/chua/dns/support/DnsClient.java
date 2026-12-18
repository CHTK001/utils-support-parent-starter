package com.chua.dns.support;

import com.chua.common.support.network.client.Client;
import com.chua.common.support.network.dns.DnsConfig;
import com.chua.common.support.network.dns.DnsRecord;
import com.chua.common.support.network.dns.DnsResolverProvider;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;
import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.CNAMERecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.EDNSOption;
import org.xbill.DNS.Message;
import org.xbill.DNS.MXRecord;
import org.xbill.DNS.NSRecord;
import org.xbill.DNS.Name;
import org.xbill.DNS.PTRRecord;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.Resolver;
import org.xbill.DNS.SOARecord;
import org.xbill.DNS.SRVRecord;
import org.xbill.DNS.Section;
import org.xbill.DNS.SimpleResolver;
import org.xbill.DNS.TXTRecord;
import org.xbill.DNS.Type;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 基于 dnsjava 的 DNS 解析客户端（SPI 别名 {@code dnsjava}）。
 *
 * <p>与 {@link DnsServer} 成对：一个应答、一个查询，都只依赖
 * {@code com.chua.common.support.network.dns} 门户，因此 scatter 等消费方按名
 * {@code DnsResolverProvider.create("dnsjava")} 即可替换实现，不需要编译期依赖本模块。</p>
 *
 * <p>上游地址取 {@link DnsConfig#getBaseUrl()}：支持 {@code 127.0.0.1:5353}、
 * {@code dns://223.5.5.5}、{@code [::1]:5353}；留空走宿主系统解析配置。
 * 缺省带 EDNS(0) 4096 负载，避免大 TXT 被截断；查询失败 / 非 NOERROR 统一返回空列表
 * （与 {@code jndi} 实现同一契约），调用方不需要区分「查不到」与「上游故障」。</p>
 *
 * <p>能力边界：只做单次查询（A/AAAA/CNAME/NS/PTR/MX/TXT/SRV/SOA/ANY），
 * 不做 AXFR/IXFR 区域传送、不做 DNSSEC 验证、不做缓存（dnsjava 的 {@code Cache}
 * 由宿主自行装配）。</p>
 *
 * <p>生命周期：实现 common 的 {@link Client} 契约。DNS 走 UDP/TCP 单次报文、没有会话，
 * 因此 {@link #connect()} 保持默认空实现，解析器在首次查询时懒创建；
 * {@link #close()} 释放缓存的解析器并把自身标记为不可用，之后再查询会懒重建（等价重连）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi(DnsResolverProvider.DNSJAVA)
public class DnsClient implements DnsResolverProvider, Client {

    /**
     * 默认 DNS 端口
     */
    private static final int DEFAULT_PORT = 53;

    /**
     * EDNS(0) 负载大小
     */
    private static final int EDNS_PAYLOAD = 4096;

    /**
     * 默认超时（毫秒）
     */
    private static final long DEFAULT_TIMEOUT_MS = 5_000L;

    private volatile DnsConfig config = DnsConfig.builder().build();
    private volatile Resolver resolver;

    /**
     * 客户端可用状态：{@link #close()} 置 false，懒建解析器（等价重连）后置 true
     */
    private volatile boolean usable = true;

    @Override
    public DnsResolverProvider config(DnsConfig config) {
        if (config != null) {
            this.config = config;
            this.resolver = null;
            this.usable = true;
        }
        return this;
    }

    @Override
    public boolean isConnected() {
        return usable;
    }

    @Override
    public void close() {
        this.usable = false;
        this.resolver = null;
        log.debug("[dns] 客户端已关闭（下次查询会懒重建解析器）");
    }

    @Override
    public List<DnsRecord> resolve(String name, String type) {
        if (name == null || name.trim().isEmpty() || type == null || type.trim().isEmpty()) {
            return Collections.emptyList();
        }
        int recordType = Type.value(type.trim().toUpperCase(Locale.ROOT));
        if (recordType < 0) {
            log.debug("[dns] 不支持的记录类型: {}", type);
            return Collections.emptyList();
        }
        try {
            Name question = Name.fromString(absolute(name.trim()));
            Message query = Message.newQuery(Record.newRecord(question, recordType, DClass.IN));
            Message response = resolver().send(query);
            if (response == null) {
                return Collections.emptyList();
            }
            int rcode = response.getHeader().getRcode();
            if (rcode != Rcode.NOERROR) {
                log.debug("[dns] 查询 {} {} 返回 {}（{}）", name, type, Rcode.string(rcode), response.getHeader());
                return Collections.emptyList();
            }
            List<Record> answers = response.getSection(Section.ANSWER);
            if (answers.isEmpty()) {
                return Collections.emptyList();
            }
            List<DnsRecord> records = new ArrayList<>(answers.size());
            for (Record answer : answers) {
                DnsRecord record = toModel(answer);
                if (record != null) {
                    records.add(record);
                }
            }
            return records;
        } catch (Exception e) {
            log.debug("[dns] 查询 {} {} 失败: {}", name, type, e.getMessage());
            return Collections.emptyList();
        }
    }

    /**
     * 当前实际使用的上游地址（未配置时返回 null，表示系统解析链路）。
     *
     * @return 上游地址或 null
     */
    public InetSocketAddress upstream() {
        InetSocketAddress address = parseAddress(config.getBaseUrl());
        return address;
    }

    private Resolver resolver() {
        Resolver current = this.resolver;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (this.resolver == null) {
                this.resolver = createResolver();
                this.usable = true;
            }
            return this.resolver;
        }
    }

    private Resolver createResolver() {
        InetSocketAddress address = parseAddress(config.getBaseUrl());
        Resolver created;
        try {
            created = address == null ? new SimpleResolver() : new SimpleResolver(address);
        } catch (IOException e) {
            throw new IllegalStateException("DNS 解析器初始化失败: " + config.getBaseUrl() + " - " + e.getMessage(), e);
        }
        long timeout = config.getTimeoutMs() > 0 ? config.getTimeoutMs() : DEFAULT_TIMEOUT_MS;
        created.setTimeout(Duration.ofMillis(timeout));
        // 注意：setEDNS(int) 的参数是 EDNS level，不是负载大小；负载走四参重载
        created.setEDNS(0, EDNS_PAYLOAD, 0, (List<EDNSOption>) null);
        log.debug("[dns] 解析器已就绪 upstream={} timeout={}ms",
                address == null ? "system" : address, timeout);
        return created;
    }

    /**
     * 解析上游地址：支持 {@code dns://host:port}、{@code host:port}、{@code host}、{@code [v6]:port}。
     *
     * @param baseUrl 配置值
     * @return 地址；空/非法返回 null（走系统解析）
     */
    static InetSocketAddress parseAddress(String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            return null;
        }
        String value = baseUrl.trim();
        if (value.regionMatches(true, 0, "dns://", 0, 6)) {
            value = value.substring(6);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            return null;
        }
        String host = value;
        int port = DEFAULT_PORT;
        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            if (end < 0) {
                return null;
            }
            host = value.substring(1, end);
            String rest = value.substring(end + 1);
            if (rest.startsWith(":")) {
                port = parsePort(rest.substring(1));
            }
        } else {
            int first = value.indexOf(':');
            int last = value.lastIndexOf(':');
            if (first > 0 && first == last) {
                host = value.substring(0, first);
                port = parsePort(value.substring(first + 1));
            }
        }
        if (host.isEmpty() || port <= 0) {
            return null;
        }
        return new InetSocketAddress(host, port);
    }

    private static int parsePort(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static DnsRecord toModel(Record record) {
        String content = content(record);
        if (content == null) {
            return null;
        }
        long ttl = record.getTTL();
        return DnsRecord.builder()
                .name(record.getName().toString(true))
                .type(Type.string(record.getType()))
                .content(content)
                .ttl(ttl > 0 && ttl < Integer.MAX_VALUE ? (int) ttl : 30)
                .build();
    }

    private static String content(Record record) {
        if (record instanceof ARecord a) {
            return a.getAddress().getHostAddress();
        }
        if (record instanceof AAAARecord a) {
            return a.getAddress().getHostAddress();
        }
        if (record instanceof CNAMERecord c) {
            return c.getTarget().toString(true);
        }
        if (record instanceof NSRecord n) {
            return n.getTarget().toString(true);
        }
        if (record instanceof PTRRecord p) {
            return p.getTarget().toString(true);
        }
        if (record instanceof MXRecord mx) {
            return mx.getPriority() + " " + mx.getTarget().toString(true);
        }
        if (record instanceof TXTRecord txt) {
            StringBuilder text = new StringBuilder();
            for (Object item : txt.getStrings()) {
                text.append(item);
            }
            return text.toString();
        }
        if (record instanceof SRVRecord srv) {
            return srv.getPriority() + " " + srv.getWeight() + " " + srv.getPort()
                    + " " + srv.getTarget().toString(true);
        }
        if (record instanceof SOARecord soa) {
            return soa.getHost() + " " + soa.getAdmin() + " " + soa.getSerial() + " "
                    + soa.getRefresh() + " " + soa.getRetry() + " " + soa.getExpire()
                    + " " + soa.getMinimum();
        }
        String text = record.rdataToString();
        return text == null || text.isEmpty() ? null : text;
    }

    private static String absolute(String name) {
        return name.endsWith(".") ? name : name + ".";
    }
}
