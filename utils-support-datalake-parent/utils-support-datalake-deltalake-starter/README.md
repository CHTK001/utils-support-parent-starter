# utils-support-delta-lake-starter

deltaLake：数据历史版本与时间旅行存储。append-only 事件日志（按受理时刻分片）+ 配置版本追加表 + 历史 Sink。SPI：`DeltaHistoryStore`（别名 `jdbc`）、`DataSink`（别名 `history`）。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-delta-lake-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-datalake-sink-starter`（`DataEnvelope` / `DataSink` 契约）与 `utils-support-common-starter`（`Engine`、`ShardRule`、`ServiceProvider`、`Json`）。主代码不依赖具体数据库引擎：引擎实例按数据源的产品名走 `Engine.create(product)` 门户解析，宿主需要装配对应厂商引擎模块（`utils-support-h2-starter`、`utils-support-mysql-starter` 等）。

## 使用

```java
import com.chua.common.support.spi.ServiceProvider;
import com.chua.datalake.support.spi.history.DeltaHistoryStore;

DeltaHistoryStore store = ServiceProvider.of(DeltaHistoryStore.class).getExtension("jdbc");
((com.chua.datalake.support.history.JdbcDeltaHistoryStore) store).withDataSource(dataSource);

long seq = store.append(event);                       // 分配全局单调 seq 并落分片表
List<DeltaEvent> asOf = store.asOfSeq(seq);           // 时间旅行（按位点，闭区间）
List<DeltaEvent> at   = store.asOfTime(at);           // 时间旅行（按受理时刻，闭区间）
List<DeltaEvent> win  = store.readRange(DeltaTimeRange.ofTime(from, to));  // 时间窗 [from, to)
long total = store.countRange(DeltaTimeRange.all());
DeltaPage page = store.readRangePage(DeltaTimeRange.all(), 1, 20);
```

`withDataSource` 是装配接线动作，不是门户方法；未接线时门户实例仍存在，但任何读写都以明确 `IllegalStateException` 失败，**不静默写内存假数据**。

## 表结构

| 表 | 作用 |
| --- | --- |
| `dl_history_event`（逻辑表，按分片键落物理表） | 事件行：`seq / trace_id / pipeline_id / service_id / source / topics_json / event_time / ingest_time / payload_json / raw_json` |
| `dl_history_event_yyyyMMdd` 等 | 分片物理表，默认按 `ingest_time` 按天（`ShardKey.DAY`），可改 `MONTH` / `HOUR` / `NUMBER` |
| `dl_history_config` | 配置版本追加表，同业务键内版本递增、不覆盖旧版 |
| `dl_history_seq` | 全局 `seq` 计数（`UPDATE … SET seq_value = seq_value + 1 WHERE id = 1`） |

- 业务行整体存 `payload_json`，**不展开成列**：历史日志职责是留痕回放，不是第二套业务表。
- 分片表由本存储按全字段 DDL 建（`CREATE TABLE IF NOT EXISTS`），不在装配期预建只有 `seq + ingest_time` 的空表。
- 数值分片（`ShardKey.NUMBER`）按 `seq` 分片，每片上限由 `withShardKey(key, numberShardSize)` 指定（缺省 10 万）。
- 引擎解析：产品名直查（`h2` / `mysql` / …），MariaDB 落空时按 `mysql` 族兜底，最终回落 `h2` 引擎。

## 时间旅行语义

- `DeltaTimeRange` 的时间窗是 `[from, to)`，位点窗是 `[seqFrom, seqTo)`；两者同时给出时按 AND 收窄（补数/回放的常用形态）。
- `asOfSeq` / `asOfTime` 是闭区间（`seq <= asOfSeq`、`ingestTime <= asOf`）。
- 开放区间必须扫全部已存在分片（含重启后从库里枚举到的历史分片），不能只读当天分片。
- `readRangePage` 是「区间先全量收窄，再按页截断」，`total` 与 `countRange` 同口径；大区间只适合管理台分页，批量补数走 `readRange`。

## 历史 Sink

`HistorySink`（`@Spi(value = "history", order = 10)`，`DataSink`）：

- `withStore(store)` 或 `withDataSource(dataSource)` 注入目标；也可在 `write(envelope, config)` 的 `config` 里给 `store` 或 `dataSource`。
- 未注入时返回 `false` 并告警，**不伪造成功**。
- `recordRaw=true` 时把 `envelope.raw`（含 `_trace`）存进 `raw_json`，默认 `false`。
- 信封的 `timestamp` 同时作为 `eventTime` 与 `ingestTime`；缺失时用当前时间。

## SPI 注册

```
META-INF/extensions/com.chua.datalake.support.spi.history.DeltaHistoryStore   jdbc=com.chua.datalake.support.history.JdbcDeltaHistoryStore
META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink              history=com.chua.datalake.support.sink.HistorySink
```

与 `JdbcSink`（写业务目标表）是不同 Sink：`history` 只写留痕表。

## 验证

`DeltaHistoryStoreTest`（5 例，真实 H2 内存库 + HikariDataSource，全部经 `DeltaHistoryStore` 门户）：

1. `seq` 从 1 起单调递增，`asOfSeq(1)` 只读第一条，早于全部事件的时刻读空；
2. 跨天分片：开放区间读回两天事件，重启后仍能枚举历史分片；
3. 分页：`total/totalPages/末页/越界页` 与区间计数同口径；`shardStats` 行数与时间跨度正确；
4. 配置版本递增不覆盖，`latestConfigVersion` 返回第二版；
5. `HistorySink.write` 后可从历史日志读回同一信封。

```bash
mvn -o test -pl utils-support-datalake-parent/utils-support-delta-lake-starter -Dmaven.test.skip=false -DskipTests=false -Dtest=DeltaHistoryStoreTest
```

模块 POM 已显式 `maven.test.skip=false` / `skipTests=false`，单独跑测试仍建议带上这两个参数。

## 边界

- 单进程写有保证；多实例依赖 `dl_history_seq` 行锁，`nextSeq` 失败时有进程内原子兜底（只差不丢）。
- `readRangePage` 全量读后截断，不是数据库级 LIMIT 下推。
- 不做数据压缩、清理、TTL 与跨库归档。
- 未在 MySQL / PostgreSQL 等真实库上做时间旅行跨库验收，仅有 H2（`MODE=MySQL`）门户测试。

## 构建

```bash
mvn -o -pl utils-support-datalake-parent/utils-support-delta-lake-starter -am compile -DskipTests
```

返回 [数据湖分组](../README.md)。
