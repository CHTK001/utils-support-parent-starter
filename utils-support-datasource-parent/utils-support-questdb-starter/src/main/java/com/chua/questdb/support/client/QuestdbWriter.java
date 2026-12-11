package com.chua.questdb.support.client;

import com.chua.common.support.utils.StringUtils;
import io.questdb.client.Sender;
import lombok.extern.slf4j.Slf4j;

import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * QuestDB ILP 写入器：基于官方 {@link Sender}（InfluxDB Line Protocol over HTTP）。
 *
 * <p>承载「连接懒创建 + 失败重置 + 关闭互斥」这套状态机，
 * 由 {@code QuestdbEngine}（实体写入）与 {@code QuestdbSeriesEngine}（时序写入）共用，
 * 避免两处各写一份 Sender 生命周期。</p>
 *
 * <p><b>写入语义</b>：每次 {@link #write} / {@link #writePoint} 结束即 {@code flush()}，
 * 失败直接抛出并重置 Sender（下次重建），不静默丢点。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class QuestdbWriter implements AutoCloseable {

    /**
     * ILP 地址（host:port），未配置时为 null
     */
    private final String address;

    /**
     * HTTP token，可为空
     */
    private final String token;

    /**
     * 用户名，可为空
     */
    private final String username;

    /**
     * 密码，可为空
     */
    private final String password;

    /**
     * 写入串行锁（Sender 非线程安全，且需与关闭互斥）
     */
    private final Object writeLock = new Object();

    /**
     * 惰性创建的 Sender
     */
    private volatile Sender sender;

    /**
     * 是否已关闭：关闭后拒绝重建连接
     */
    private volatile boolean closed;

    /**
     * 构造写入器。
     *
     * @param address  ILP 地址（host:port），为空时写入不可用
     * @param token    HTTP token
     * @param username 用户名
     * @param password 密码
     */
    public QuestdbWriter(String address, String token, String username, String password) {
        this.address = StringUtils.isBlank(address) ? null : address.trim();
        this.token = StringUtils.isEmpty(token) ? null : token;
        this.username = StringUtils.isEmpty(username) ? null : username;
        this.password = password;
    }

    /**
     * 写入是否可用（已配置地址且未关闭）。
     *
     * @return 可用返回 true
     */
    public boolean isAvailable() {
        return address != null && !closed;
    }

    /**
     * 写入一个时序点：指标名作为列名（宽表），监控目标作为 symbol。
     *
     * @param table      测量名/表名
     * @param symbolCol  symbol 列名
     * @param symbolVal  symbol 值
     * @param metricName 指标列名
     * @param value      指标值
     * @param timestamp  毫秒时间戳
     */
    public void writePoint(String table, String symbolCol, String symbolVal,
                           String metricName, double value, long timestamp) {
        write(table, symbolCol, symbolVal, Map.of(metricName, value), timestamp);
    }

    /**
     * 写入一行：列按值类型自动选择 ILP 列类型（long / double / boolean / string）。
     *
     * @param table       表名
     * @param symbolCol   symbol 列名，为空表示不写 symbol
     * @param symbolVal   symbol 值
     * @param columns     列名 → 值（值可为 null，null 列跳过）
     * @param timestamp   毫秒时间戳
     * @throws IllegalStateException 未配置地址、已关闭或写入失败
     */
    public void write(String table, String symbolCol, String symbolVal,
                      Map<String, ?> columns, long timestamp) {
        if (!isAvailable()) {
            throw new IllegalStateException("QuestDB 写入器不可用（未配置地址或已关闭）");
        }
        try {
            synchronized (writeLock) {
                Sender current = sender();
                Sender row = current.table(table);
                if (StringUtils.isNotEmpty(symbolCol) && symbolVal != null) {
                    row = row.symbol(symbolCol, symbolVal);
                }
                if (columns != null) {
                    for (Map.Entry<String, ?> entry : columns.entrySet()) {
                        String column = entry.getKey();
                        Object value = entry.getValue();
                        if (value == null || StringUtils.isBlank(column)) {
                            continue;
                        }
                        if (value instanceof Double || value instanceof Float) {
                            row.doubleColumn(column, ((Number) value).doubleValue());
                        } else if (value instanceof Number number) {
                            row.longColumn(column, number.longValue());
                        } else if (value instanceof Boolean bool) {
                            row.boolColumn(column, bool);
                        } else {
                            row.stringColumn(column, value.toString());
                        }
                    }
                }
                // 逐行同步刷写：失败必须抛出，绝不静默丢弃
                row.at(timestamp, ChronoUnit.MILLIS);
                current.flush();
            }
        } catch (RuntimeException e) {
            log.error("[QuestDB] 写入失败 table={}", table, e);
            resetSender();
            throw new IllegalStateException("QuestDB 写入失败 table=" + table + ": " + e.getMessage(), e);
        }
    }

    /**
     * 获取（或创建）Sender。
     *
     * @return Sender
     * @throws IllegalStateException 已关闭
     */
    private Sender sender() {
        Sender current = this.sender;
        if (current != null) {
            return current;
        }
        synchronized (writeLock) {
            if (closed) {
                throw new IllegalStateException("QuestDB 写入器已关闭，拒绝建立新连接");
            }
            if (this.sender == null) {
                Sender.LineSenderBuilder builder = Sender.builder(Sender.Transport.HTTP)
                        .address(address)
                        .autoFlushRows(1);
                if (token != null) {
                    builder.httpToken(token);
                } else if (username != null) {
                    builder.httpUsernamePassword(username, password == null ? "" : password);
                }
                this.sender = builder.build();
            }
            return this.sender;
        }
    }

    /**
     * 丢弃已损坏的 Sender，下次写入重建。
     */
    private void resetSender() {
        synchronized (writeLock) {
            Sender current = this.sender;
            this.sender = null;
            if (current != null) {
                try {
                    current.close();
                } catch (RuntimeException e) {
                    log.debug("[QuestDB] Sender 关闭异常: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * 关闭写入器并释放 Sender。
     */
    @Override
    public void close() {
        closed = true;
        resetSender();
    }
}