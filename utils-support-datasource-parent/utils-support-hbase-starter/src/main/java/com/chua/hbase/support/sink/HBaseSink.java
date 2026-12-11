package com.chua.hbase.support.sink;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.sink.DataSink;
import lombok.extern.slf4j.Slf4j;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.hbase.HBaseConfiguration;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.ConnectionFactory;
import org.apache.hadoop.hbase.client.Put;
import org.apache.hadoop.hbase.client.Table;
import org.apache.hadoop.hbase.util.Bytes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * HBase Sink — 把管线数据写成 HBase 行（datalake {@link DataSink}，SPI 键 {@code hbase}）。
 *
 * <p>一行 = 一条 envelope：rowkey 由 {@code rowkeyField} 指定的业务字段决定，
 * 缺省用 {@code traceId}，再缺省用「时间戳-序号」（保证不覆盖已有行）。</p>
 *
 * <h2>配置（管线 DSL 的 sink 配置，优先于实例配置）</h2>
 * <pre>
 * {"type": "hbase", "quorum": "127.0.0.1:2181", "table": "datalake_event",
 *  "columnFamily": "cf", "rowkeyField": "id"}
 * </pre>
 *
 * <p>未配置 {@code table} 时依次取 {@code envelope.pipelineId}、{@code datalake_event}；
 * 列族默认 {@code cf}，需与表定义一致。</p>
 *
 * <p><b>未实测</b>：本机没有 HBase 集群，真实写入链路未联调；单元测试用
 * {@link Connection} 替身（只替换外部数据库）验证 rowkey/列族/值编码与失败语义。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("hbase")
public class HBaseSink implements DataSink {

    /**
     * 默认表名
     */
    private static final String DEFAULT_TABLE = "datalake_event";

    /**
     * 默认列族
     */
    private static final String DEFAULT_COLUMN_FAMILY = "cf";

    /**
     * HBase 连接（可注入；本类自建的才在 stop 时关闭）
     */
    private volatile Connection connection;

    /**
     * 是否由本类创建连接
     */
    private volatile boolean ownsConnection;

    /**
     * 实例级表名与列族
     */
    private volatile String table;
    private volatile String columnFamily = DEFAULT_COLUMN_FAMILY;

    /**
     * rowkey 取值的字段名
     */
    private volatile String rowkeyField;

    /**
     * 缺省 rowkey 的序号（保证同一毫秒内多条不互相覆盖）
     */
    private final AtomicLong seq = new AtomicLong();

    /**
     * 无参构造（SPI）。
     */
    public HBaseSink() {
    }

    /**
     * 注入已有连接构造（宿主复用连接，或测试替换外部数据库）。
     *
     * @param connection HBase 连接
     */
    public HBaseSink(Connection connection) {
        this.connection = connection;
        this.ownsConnection = false;
    }

    /**
     * 注入连接。
     *
     * @param connection HBase 连接
     * @return this
     */
    public HBaseSink withConnection(Connection connection) {
        this.connection = connection;
        this.ownsConnection = false;
        return this;
    }

    /**
     * 设置实例级表名与列族。
     *
     * @param table        表名
     * @param columnFamily 列族
     * @return this
     */
    public HBaseSink withTable(String table, String columnFamily) {
        this.table = table;
        if (StringUtils.isNotBlank(columnFamily)) {
            this.columnFamily = columnFamily;
        }
        return this;
    }

    /**
     * 设置 rowkey 取值字段。
     *
     * @param rowkeyField 业务字段名（缺省用 traceId）
     * @return this
     */
    public HBaseSink withRowkeyField(String rowkeyField) {
        this.rowkeyField = rowkeyField;
        return this;
    }

    @Override
    public String type() {
        return "hbase";
    }

    @Override
    public void start() {
        log.info("[datalake-sink] HBaseSink 启动, table={}, columnFamily={}", table, columnFamily);
    }

    @Override
    public void stop() {
        if (ownsConnection) {
            Connection current = this.connection;
            this.connection = null;
            if (current != null) {
                try {
                    current.close();
                } catch (Exception e) {
                    log.warn("[datalake-sink] HBaseSink 关闭连接失败: {}", e.getMessage());
                }
            }
        }
        log.info("[datalake-sink] HBaseSink 停止");
    }

    @Override
    public boolean write(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope == null ? null : envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            log.warn("[datalake-sink] HBaseSink 跳过空数据: traceId={}",
                    envelope == null ? null : envelope.getTraceId());
            return false;
        }
        Connection conn = resolveConnection(config);
        if (conn == null) {
            log.error("[datalake-sink] HBaseSink 未配置连接, 数据未写入: traceId={}",
                    envelope.getTraceId());
            return false;
        }
        String tableName = resolveTable(envelope, config);
        String family = resolve(config, "columnFamily", columnFamily);
        String rowkey = resolveRowkey(envelope, parsed, config);

        List<byte[]> columns = new ArrayList<>();
        List<byte[]> values = new ArrayList<>();
        for (Map.Entry<String, Object> entry : parsed.entrySet()) {
            if (entry.getKey().startsWith("_cdc_") || entry.getValue() == null) {
                continue;
            }
            columns.add(Bytes.toBytes(entry.getKey()));
            values.add(Bytes.toBytes(toCellValue(entry.getValue())));
        }
        if (columns.isEmpty()) {
            log.warn("[datalake-sink] HBaseSink 无可写入列: traceId={}", envelope.getTraceId());
            return false;
        }
        try (Table hbaseTable = conn.getTable(TableName.valueOf(tableName))) {
            Put put = new Put(Bytes.toBytes(rowkey));
            byte[] familyBytes = Bytes.toBytes(family);
            for (int i = 0; i < columns.size(); i++) {
                put.addColumn(familyBytes, columns.get(i), values.get(i));
            }
            hbaseTable.put(put);
            return true;
        } catch (Exception e) {
            log.error("[datalake-sink] HBaseSink 写入失败: table={}, rowkey={}, traceId={}, cause={}",
                    tableName, rowkey, envelope.getTraceId(), e.getMessage(), e);
            return false;
        }
    }

    @Override
    public com.chua.common.support.lang.datasource.engine.EngineDataSource<?> getDataSource() {
        return null;
    }

    /**
     * 取连接：已注入优先；否则按 quorum 建（实例内复用）。
     */
    private Connection resolveConnection(Map<String, Object> config) {
        Connection existing = this.connection;
        if (existing != null) {
            return existing;
        }
        String quorum = resolve(config, "quorum", null);
        if (StringUtils.isBlank(quorum)) {
            return null;
        }
        synchronized (this) {
            if (this.connection == null) {
                try {
                    Configuration conf = HBaseConfiguration.create();
                    conf.set("hbase.zookeeper.quorum", quorum);
                    this.connection = ConnectionFactory.createConnection(conf);
                    this.ownsConnection = true;
                } catch (Exception e) {
                    log.error("[datalake-sink] HBaseSink 连接创建失败: quorum={}", quorum, e);
                    return null;
                }
            }
            return this.connection;
        }
    }

    /**
     * 目标表：config → 实例配置 → pipelineId → 默认。
     */
    private String resolveTable(DataEnvelope envelope, Map<String, Object> config) {
        String fromConfig = resolve(config, "table", table);
        if (StringUtils.isNotBlank(fromConfig)) {
            return fromConfig;
        }
        if (envelope != null && StringUtils.isNotBlank(envelope.getPipelineId())) {
            return envelope.getPipelineId();
        }
        return DEFAULT_TABLE;
    }

    /**
     * rowkey：业务字段 → traceId → 「时间戳-序号」。
     */
    private String resolveRowkey(DataEnvelope envelope, Map<String, Object> parsed, Map<String, Object> config) {
        String field = resolve(config, "rowkeyField", rowkeyField);
        if (StringUtils.isNotBlank(field) && parsed.get(field) != null) {
            return String.valueOf(parsed.get(field));
        }
        if (envelope != null && StringUtils.isNotBlank(envelope.getTraceId())) {
            return envelope.getTraceId();
        }
        long now = envelope != null && envelope.getTimestamp() > 0
                ? envelope.getTimestamp() : System.currentTimeMillis();
        return now + "-" + seq.incrementAndGet();
    }

    /**
     * 单元格取值：嵌套结构转 JSON，其余转字符串（HBase 只存字节）。
     */
    private static String toCellValue(Object value) {
        if (value instanceof Map || value instanceof Iterable || value instanceof Object[]) {
            return Json.toJson(value);
        }
        return String.valueOf(value);
    }

    /**
     * 读取配置：本次 config 优先。
     */
    private static String resolve(Map<String, Object> config, String key, String fallback) {
        Object value = config == null ? null : config.get(key);
        if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
            return String.valueOf(value);
        }
        return fallback;
    }
}