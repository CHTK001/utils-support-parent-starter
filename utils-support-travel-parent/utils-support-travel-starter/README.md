# utils-support-travel-starter

时间回溯核心模块：保存原始行记录（数据库变更、数据湖事件），支持按位点/时间/行的回溯读取与策略清理。

## 定位

- 本模块只提供**模型 + 门户 + 实现**，不含 Spring 装配与 REST 端点（见 `spring-support-travel-starter`）。
- 依赖方向：`utils-*` 内部；不依赖任何业务 starter。

## 使用

### 取存储实现（SPI）

```java
// 内存实现（测试/本地）
TimeRawEngine memory = ServiceProvider.of(TimeRawEngine.class).getExtension("memory");

// JDBC 实现：宿主注入数据源后接线
JdbcTimeRawEngine jdbc = (JdbcTimeRawEngine)
        ServiceProvider.of(TimeRawEngine.class).getExtension("jdbc");
jdbc.withDataSource(dataSource);
```

### 写入一条数据库变更

```java
CdcEvent event = ...; // Debezium / CdcEngine 回调
Map<String, Object> before = event.before();
Map<String, Object> after = event.after();
TimeRawRecord record = new TimeRawRecord(
        0L, "db-change", "ds-1", event.database(), event.table(), event.op(),
        RowDiffer.pkHash(after, Set.of("id")),
        before, after, RowDiffer.changedMap(before, after),
        "", event.timestamp(), System.currentTimeMillis(), 0L, 0L,
        "", traceId, position, Map.of());
long seq = engine.append(record);
```

### 回溯读取

```java
TimeRawPage page = engine.read(new TimeRawQuery(
        null, null, "demo", "orders", null, null, null, null, null,
        null, null, null, TimeRawWindow.of(fromMillis, toMillis), null, 1, 20));
List<TimeRawRecord> versions = engine
        .read(TimeRawQuery.ofRow("demo", "orders", pkHash)).rows();
```

### 策略清理（与备份保留策略同口径）

```java
CleanFlow flow = CleanFlow.create(CleanPolicy.of(30, 10_000), 1_000)
        .register(new TravelCleanProvider(engine));
CleanSummary summary = flow.cleanAll();
```

## SPI 清单

| 接口 | 别名 | 实现 |
| --- | --- | --- |
| `com.chua.travel.spi.TimeRawEngine` | `jdbc` / `memory` / `file` / `redis` | `JdbcTimeRawEngine` / `MemoryTimeRawEngine` / `FileTimeRawEngine` / `RedisTimeRawEngine`（redis 在 `utils-support-travel-redis-starter`） |
| `com.chua.datalake.support.spi.sink.DataSink` | `history` | `TravelHistorySink`（只写） |
| `com.chua.travel.spi.ChangeCapture` | `cdc` / `jdbc-diff` | `CdcChangeCapture` / `JdbcDiffCapture`（在 `utils-support-travel-cdc-starter`） |

## 能力边界

- JDBC 实现的 `purge(limit)` 按分片粒度近似，不是精确上限。
- 无时间窗的全量回溯会扫描全部分片，百万级数据应先按落库时间收窄。
- 内存实现不落盘，进程退出即丢，仅用于测试与本地运行。
