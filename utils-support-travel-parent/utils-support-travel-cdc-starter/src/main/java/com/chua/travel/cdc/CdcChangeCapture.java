package com.chua.travel.cdc;

import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.travel.diff.RowDiffer;
import com.chua.travel.model.TimeRawRecord;
import com.chua.travel.spi.CaptureConfig;
import com.chua.travel.spi.ChangeCapture;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * CDC 变更捕获（SPI {@code cdc}）：经 {@link CdcEngine} 门户订阅，归一化为 {@link TimeRawRecord}。
 *
 * <p>协议按连接串解析后向 {@code CdcEngine} 扩展点路由（{@code mysql}/{@code postgresql}/
 * {@code sqlserver}/{@code redis}/{@code file}），本实现不认识任何数据库产品细节；
 * 未装对应引擎实现时启动即明确失败，不静默空转。</p>
 *
 * <h2>记录口径</h2>
 * <ul>
 *   <li>{@code kind=db-change}，{@code sourceId} 取配置 {@code source-id}（可空）；</li>
 *   <li>{@code changed} 由 {@link RowDiffer#changedMap} 逐列计算——INSERT 全列「新增」、
 *       DELETE 全列「删除」、UPDATE 只留真正变化的列；</li>
 *   <li>{@code expireAt} 取配置 {@code ttl}（毫秒，0 不过期）；位点取引擎当前位点。</li>
 * </ul>
 *
 * <p>捕获实现不持有存储：调用方在 {@code sink} 里组合 {@code TimeRawEngine} 落库，
 * 失败抛出即不推进位点（至少一次语义，重复由消费方按 seq/位点幂等）。</p>
 *
 * @author CH
 * @since 4.0.0.53
 */
@Spi(value = "cdc", order = 10)
public class CdcChangeCapture implements ChangeCapture {

    /**
     * 当前引擎实例（每次启动独立）。
     */
    private volatile CdcEngine engine;

    /**
     * 已推到位点。
     */
    private final AtomicReference<String> position = new AtomicReference<>("");

    @Override
    public String name() {
        return "cdc";
    }

    @Override
    public boolean available() {
        try {
            return !ServiceProvider.of(CdcEngine.class).getExtensions().isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void start(CaptureConfig config, Consumer<TimeRawRecord> sink) throws Exception {
        if (config == null || config.jdbcUrl() == null || config.jdbcUrl().isBlank()) {
            throw new IllegalArgumentException("捕获配置缺少连接串（jdbcUrl 不能为空）");
        }
        if (sink == null) {
            throw new IllegalArgumentException("记录消费者不能为空");
        }
        String protocol = protocolOf(config.jdbcUrl());
        CdcEngine candidate = find(protocol);
        if (candidate == null) {
            throw new IllegalStateException("没有接管协议 " + protocol + " 的 CdcEngine 实现"
                    + "（需装配 Debezium / Redis / File 等对应引擎模块，或把扩展点登记到 META-INF/extensions）");
        }
        this.engine = candidate;
        candidate.subscribe(config.jdbcUrl(), config.username(), config.password(),
                config.tables(), config.fromPosition(), event -> sink.accept(toRecord(config, event)));
        this.position.set(candidate.position() == null ? "" : candidate.position());
    }

    @Override
    public void stop() {
        CdcEngine current = engine;
        engine = null;
        if (current != null) {
            try {
                current.stop();
            } catch (Exception ignored) {
                // 停订阅失败不改变调用方状态
            }
        }
    }

    @Override
    public String position() {
        CdcEngine current = engine;
        if (current == null) {
            return position.get();
        }
        String currentPosition = current.position();
        if (currentPosition != null && !currentPosition.isBlank()) {
            position.set(currentPosition);
        }
        return position.get();
    }

    /**
     * 按协议名取第一个接管的引擎实现（每次新建实例，避免多捕获共享同一订阅）。
     *
     * @param protocol 协议名
     * @return 引擎，未命中返回 null
     */
    private CdcEngine find(String protocol) {
        ServiceProvider<CdcEngine> spi = ServiceProvider.of(CdcEngine.class);
        for (String alias : spi.getExtensions()) {
            try {
                CdcEngine candidate = spi.getNewExtension(alias);
                if (candidate != null && candidate.supports(protocol)) {
                    return candidate;
                }
            } catch (Throwable ignored) {
                // 单个实现初始化失败只跳过它自己
            }
        }
        return null;
    }

    /**
     * 事件归一化为原始记录。
     *
     * @param config 配置
     * @param event  CDC 事件
     * @return 记录
     */
    private TimeRawRecord toRecord(CaptureConfig config, CdcEvent event) {
        Map<String, Object> before = event.before();
        Map<String, Object> after = event.after();
        Map<String, Object> keyRow = after != null && !after.isEmpty() ? after : before;
        Set<String> pkColumns = columnsOf(String.valueOf(config.options().getOrDefault("pk-columns", "")));
        long now = System.currentTimeMillis();
        String sourceId = String.valueOf(config.options().getOrDefault("source-id", ""));
        long ttl = config.ttlMillis();
        return new TimeRawRecord(0L, "db-change", sourceId,
                event.database(), event.table(), event.op(),
                RowDiffer.pkHash(keyRow, pkColumns),
                before, after, RowDiffer.changedMap(before, after),
                "", event.timestamp(), now, 0L,
                ttl > 0 ? now + ttl : 0L,
                String.valueOf(config.options().getOrDefault("actor", "")),
                String.valueOf(config.options().getOrDefault("trace-id", "")),
                position(), Map.of());
    }

    /**
     * 逗号分隔列名解析（空返回空集合，退化为整行指纹）。
     *
     * @param raw 原始串
     * @return 列名集合
     */
    private static Set<String> columnsOf(String raw) {
        Set<String> columns = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return columns;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                columns.add(trimmed);
            }
        }
        return columns;
    }

    /**
     * 解析连接串协议名。
     *
     * @param url 连接串
     * @return 协议名（jdbc:mysql: → mysql；redis:// → redis；文件路径 → file）
     */
    static String protocolOf(String url) {
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("jdbc:")) {
            int idx = lower.indexOf(':', 5);
            return idx > 5 ? lower.substring(5, idx) : "jdbc";
        }
        int scheme = lower.indexOf("://");
        if (scheme > 0) {
            return lower.substring(0, scheme);
        }
        return "file";
    }
}
