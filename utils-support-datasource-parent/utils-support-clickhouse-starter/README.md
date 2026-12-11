# utils-support-clickhouse-starter

> utils 数据源体系的 **ClickHouse 适配模块**：把 `Engine` / `ReactorEngine` / `SeriesEngine` / `ScriptConverter` / `ActiveCollector` 五个 SPI 扩展点接到 ClickHouse，提供 JDBC（HikariCP 连接池）与 R2DBC 两条访问路径、时序存储、迁移脚本方言转换，以及按游标列增量轮询的主动采集。
>
> 版本：`4.0.0.51`｜JDK：`25`（`maven.compiler.release=25`）｜包名：`com.chua.clickhouse.support`（子包 `engine`、`flyway`、`collector`）

---

## 目录

- [1. 模块定位](#1-模块定位)
- [2. 核心 API 与速查表](#2-核心-api-与速查表)
- [3. 快速开始](#3-快速开始)
- [4. 配置项](#4-配置项)
- [5. SPI 扩展点](#5-spi-扩展点)
- [6. 构建与依赖](#6-构建与依赖)
- [7. 边界：这些能力不在本模块](#7-边界这些能力不在本模块)

---

## 1. 模块定位

### 1.1 Maven 坐标

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-clickhouse-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

### 1.2 它是什么 / 不是什么

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 定位 | ClickHouse 的 JDBC / R2DBC 驱动适配（同步侧 `ClickHouseEngine`、响应式侧 `ClickHouseReactorEngine`）、时序存储实现（`ClickHouseSeriesEngine`）、迁移脚本转换（`ClickHouseScriptConverter`）与主动采集器（`ClickHouseActiveCollector`） | 不是 ClickHouse 服务端，也不是 ClickHouse 管理控制台 |
| 形态 | 纯 SPI 扩展模块：6 个类 + 5 个 `META-INF/extensions` 登记文件，统一按扩展键 `clickhouse` 装配 | 不是 Spring Boot 自动装配 starter：无 `spring.factories`、无任何配置属性键 |
| 依赖 | 只携带 HikariCP、reactor-core 与 ClickHouse 官方 `clickhouse-jdbc` / `clickhouse-r2dbc` 驱动；`datalake-sink` 契约以 `optional` 引入 | 不定义 ClickHouse 方言（`Dialect` 由 `utils-support-datasource-starter` 提供，本模块经 `Dialect.require("clickhouse")` 消费） |

### 1.3 模块组成（全部源码，共 6 个类）

| 角色 | 全限定名 | 说明 |
| --- | --- | --- |
| 同步引擎 | `com.chua.clickhouse.support.engine.ClickHouseEngine` | `@Spi("clickhouse")`，继承 `JdbcEngine`；HikariCP 连接池；`@since 4.0.0.42` |
| 响应式引擎 | `com.chua.clickhouse.support.engine.ClickHouseReactorEngine` | `@Spi("clickhouse")`，继承 `JdbcReactorEngine`；`@since 4.0.0.42` |
| 脚本转换器 | `com.chua.clickhouse.support.flyway.ClickHouseScriptConverter` | `@Spi(value = "clickhouse", order = 100)`，继承 `DefaultScriptConverter`；`@since 4.0.0.42` |
| 时序引擎 | `com.chua.clickhouse.support.engine.ClickHouseSeriesEngine` | `@Spi("clickhouse")`，实现 `SeriesEngine`；长表 `MergeTree` + `toStartOfInterval` 聚合下推；`@since 4.0.0.51` |
| 主动采集器 | `com.chua.clickhouse.support.collector.ClickHouseActiveCollector` | `@Spi("clickhouse")`，实现 `ActiveCollector`（datalake）；游标列增量轮询；`@since 4.0.0.51` |
| 地址解析（内部） | `com.chua.clickhouse.support.engine.ClickHouseEngineSupport` | 时序引擎与采集器共用的 `[host, port, database]` 解析，逻辑只此一份；不注册 SPI |

---

## 2. 核心 API 与速查表

### 2.1 ClickHouseEngine（同步）

```java
// 五要素快捷注册：内部转成 DataSourceOptions 后走完整注册流程
Engine addDataSource(String name, String host, int port, String database,
                     String username, String password)

// 完整选项注册：支持隧道穿透（options.tunnel() 非 null 时改走 127.0.0.1:隧道端口）
Engine addDataSource(DataSourceOptions options)
```

行为要点（与源码一致）：

- 注册前经 `JdbcUrl.checkHost / checkPort / checkDatabase` 校验；
- 生成 JDBC URL：`jdbc:clickhouse://host:port/database`（ClickHouse HTTP 端口，通常为 8123，见源码注释）；
- 连接池为 `HikariDataSource`，`setMaximumPoolSize(10)`（固定值，未开放配置）；
- 方言固定取 `Dialect.require("clickhouse")`；
- 数据源封装的 `setSource(...)` 在运行期抛 `UnsupportedOperationException`（更换数据源需重新 `addDataSource`）。

### 2.2 ClickHouseReactorEngine（响应式）

```java
public ClickHouseReactorEngine()                       // 内部持有同步 ClickHouseEngine
ClickHouseReactorEngine addDataSource(String name, String host, int port,
                     String database, String username, String password)
```

- 当前为**伪响应式**实现：`boundedElastic` 调度上执行阻塞 JDBC 调用，与同步引擎共用同一套数据源配置；
- `addDataSource(...)` 先委托同步引擎注册，再经 `registerJdbcDataSource` 走 `JdbcReactorEngine.addDataSource(name, jdbcUrl, user, pwd)`：`jdbc:` URL 自动转 `r2dbc:`，类路径存在 `clickhouse-r2dbc` 驱动时建立 R2DBC 连接工厂，失败则降级为纯 JDBC 路径；
- 需要真正非阻塞路径时，直接调用父类 `addDataSource(name, "jdbc:clickhouse://...", user, pwd)`，由驱动自动转换为 R2DBC 连接（见源码类注释）。

### 2.3 ClickHouseScriptConverter（迁移脚本方言转换）

`supports("clickhouse")` 精确匹配协议名；`convert(statement, protocol)` 的处理规则：

| 输入（MySQL 风格） | 输出（ClickHouse） |
| --- | --- |
| `ALTER TABLE t ADD COLUMN [IF NOT EXISTS] c ...` | 返回 `null`，整条跳过（ClickHouse 不接受 `IF NOT EXISTS`，且无 `information_schema` 可做元数据守卫） |
| `AUTO_INCREMENT`（含表尾 `AUTO_INCREMENT=100`）、`ON UPDATE CURRENT_TIMESTAMP` | 剥离 |
| `TINYINT` / `SMALLINT` / `MEDIUMINT` / `INT`(`INTEGER`) / `BIGINT`（先剥离显示宽度如 `INT(11)`） | `Int8` / `Int16` / `Int32` / `Int32` / `Int64` |
| `DATETIME` / `TIMESTAMP`（含精度括号） | `DateTime` |
| `TINYTEXT` / `TEXT` / `MEDIUMTEXT` / `LONGTEXT` / `*BLOB` / `BINARY` / `VARBINARY` / `JSON` | `String` |
| `DOUBLE` / `FLOAT` / `REAL`（含精度括号） | `Float64` |
| `NOW()` / `IFNULL(a,b)` | `now()` / `ifNull(a,b)` |
| 反引号标识符、`INSERT IGNORE`、`CONCAT`、`CURRENT_TIMESTAMP` | 原样保留（ClickHouse 兼容） |

### 2.4 ClickHouseSeriesEngine（时序存储）

```java
// SPI 构造（url 支持 jdbc:clickhouse:// / http:// / host:port 三种写法）
ClickHouseSeriesEngine(Properties props)   // url / username / password / database / table
ClickHouseSeriesEngine(String url, String username, String password, String database, String table)
ClickHouseSeriesEngine(Engine engine)      // 复用外部连接池，不拥有其生命周期
```

行为要点：

- **长表存储**（`target / monitor_id / metric_name / value / ts`，`MergeTree` 按 `(target, monitor_id, metric_name, ts)` 排序），默认表名 `monitor_metric`，可经 `table` 覆盖；
- 曲线查询用 `toStartOfInterval(ts, INTERVAL ? SECOND) + avg(value)` **在库侧聚合**，只回聚合点（不拉明细）；`window` 支持 `30s/5m/1h/2d`，非法回退 5 分钟；
- `metrics()` 走 `SELECT DISTINCT metric_name`；`series(null metric)` 仅在指标唯一时推断，多指标抛 `IllegalArgumentException`（不合并曲线）；
- `purge()` 用 `ALTER TABLE ... DELETE`（异步 mutation），按契约返回 `-1` 表示「已提交但条数不可统计」；
- 表不存在时 `metrics/series/purge` 按无数据返回，其余异常抛 `IllegalStateException`。

### 2.5 ClickHouseActiveCollector（datalake 主动采集）

```java
ClickHouseActiveCollector(Properties props)  // url / username / password / database /
                                             // cursor-column（默认 ts）/ poll-interval-ms（默认 2000）/ batch-size（默认 500）
ClickHouseActiveCollector(Engine engine)     // 复用外部连接池
ClickHouseActiveCollector(Engine engine, String cursorColumn, long pollIntervalMs, int batchSize)

void registerMapping(String table, String pipelineId)   // topic = 表名 或 库.表
int  pollOnce()                                        // 手动触发一轮（测试/补采）
```

行为要点：

- 轮询 SQL 固定为 `SELECT * FROM <table> WHERE <cursor> > ? ORDER BY <cursor> ASC LIMIT <batch>`，
  **不监听端口**（`start(int port)` 的 `port` 不参与行为）；
- 每个 topic 独立游标，**批次全部交付成功才推进**；`DataHandler.handle` 抛异常时游标原地不动，下一轮重投（至少一次）；
- 游标列必须单调递增、尽量唯一；多条记录共享同一游标值且跨批次边界时可能漏读，属游标轮询的固有取舍；
- `start` 在未配置 url / 无 `SqlExecutor` 时**显式抛 `IllegalStateException`**，不假装运行；`stop()` 与 `close()` 幂等；
- `getStatus()` 暴露 `protocol / running / mappings / topics / cursorColumn / pollIntervalMs / batchSize / collected / failed / lastError / available`。

### 2.6 常用能力速查表

| 需求 | 入口 | 说明 |
| --- | --- | --- |
| 创建同步引擎 | `new ClickHouseEngine()` 或 `Engine.create("clickhouse")` | SPI 扩展键 `clickhouse` |
| 注册数据源（快捷） | `engine.addDataSource("default", "localhost", 8123, "db", "user", "pwd")` | 自动拼 `jdbc:clickhouse://`，HikariCP 最大 10 连接 |
| 注册数据源（含隧道） | `engine.addDataSource(DataSourceOptions)` | `tunnel` 非 null 时改走 `127.0.0.1:隧道端口` |
| Lambda 查询 | `engine.query(User.class).eq(...).list()` | 继承自 `JdbcEngine` / `Engine` |
| 原生 SQL | `engine.querySql(sql, params)` / `engine.execute(sql, params)` | 另有 `queryOne` / `queryValue` / `count` / `exists` / `queryPage` / `batchSql` |
| 创建响应式引擎 | `new ClickHouseReactorEngine()` | SPI 扩展键 `clickhouse`（`ReactorEngine` 扩展点） |
| 响应式查询 / 写入 | `engine.query(sql, params)` → `Flux<Map<String,Object>>`；`engine.execute(sql, params)` → `Mono<Integer>`；`engine.batch(sql, List<Object[]>)` → `Flux<Integer>` | 继承自 `JdbcReactorEngine` |
| 迁移脚本转 ClickHouse 方言 | `ClickHouseScriptConverter` | `ScriptConverter` SPI 键 `clickhouse`，order=100 |
| 时序写入 / 曲线 | `SeriesEngine`（`ClickHouseSeriesEngine`） | SPI 键 `clickhouse`；`plugin.monitor.timeseries.engine=clickhouse` 时由 monitor 装配 |
| 主动采集入管线 | `ActiveCollector`（`ClickHouseActiveCollector`） | SPI 键 `clickhouse`；`registerMapping(表, 管线)` + `start(port)` |

---

## 3. 快速开始

### 3.1 同步访问（JDBC + HikariCP）

```java
import com.chua.clickhouse.support.engine.ClickHouseEngine;
import com.chua.common.support.lang.datasource.engine.DataSourceOptions;

ClickHouseEngine engine = new ClickHouseEngine();
engine.addDataSource(new DataSourceOptions("default", "localhost", 8123, "default", "default", "", null));

List<User> users = engine.query(User.class).list();                  // Lambda 查询
List<Map<String, Object>> rows = engine.querySql("SELECT * FROM user WHERE age > ?", 18);

engine.close();
```

也可走 SPI 创建：`Engine engine = Engine.create("clickhouse");`（扩展键未注册时抛可定位异常）。

### 3.2 响应式访问（R2DBC / JDBC 兜底）

```java
ClickHouseReactorEngine engine = new ClickHouseReactorEngine();
engine.addDataSource("default", "localhost", 8123, "default", "default", "");
Flux<User> users = engine.query(User.class).eq(User::getName, "张三").list();
```

### 3.3 迁移脚本方言转换

`ClickHouseScriptConverter` 由迁移机制按 `ScriptConverter` SPI（键 `clickhouse`）自动选用；也可手动调用：

```java
ScriptConverter converter = ServiceProvider.of(ScriptConverter.class).getExtension("clickhouse");
String clickhouseDdl = converter.convert(mysqlDdl, "clickhouse");   // 返回 null 表示该语句应跳过
```

> 前提（源码注释明确）：`CREATE TABLE` 需按「每列一行」的对齐格式书写，行内 `KEY` / `UNIQUE KEY` 的整行剥离依赖该格式；ClickHouse 的 `ENGINE` 子句是必须的，本转换器只剥离 MySQL 尾属性、不负责合成 `ENGINE = MergeTree`。

### 3.4 时序存储（monitor 装配路径）

```java
Properties props = new Properties();
props.setProperty("url", "jdbc:clickhouse://127.0.0.1:8123/monitor");
props.setProperty("username", "default");
props.setProperty("password", "");
SeriesEngine series = ServiceProvider.of(SeriesEngine.class).getNewExtension("clickhouse", props);

series.writePoint("monitor_metric", 1L, "cpu_usage", 25.5, System.currentTimeMillis());
List<List<Object>> curve = series.series("monitor_metric", 1L, "cpu_usage", 1, "5m");
```

monitor 侧只需把 `plugin.monitor.timeseries.engine` 配成 `clickhouse`（装配逻辑在
`spring-api-support-common-monitor-starter` 的 `SeriesEngineConfiguration`，本模块不重启宿主）。

### 3.5 主动采集（datalake 管线）

```java
Properties props = new Properties();
props.setProperty("url", "jdbc:clickhouse://127.0.0.1:8123/monitor");
props.setProperty("cursor-column", "ts");
ActiveCollector collector = ServiceProvider.of(ActiveCollector.class).getNewExtension("clickhouse", props);

collector.setHandler((pipelineId, envelope) -> pipelineEngine.execute(pipelineId, envelope));
collector.registerMapping("metric_events", "pipeline-001");   // topic = 表名
collector.start(0);                                          // 轮询式，端口不参与
// 手动补采：collector.pollOnce();
collector.stop();
```

---

## 4. 配置项

**无 Spring 配置键。** 本模块 `src/main/resources` 下只有 5 个 SPI 扩展登记文件，没有 `spring.factories` / `AutoConfiguration.imports` / `application.yml`，源码中也没有任何 `@ConfigurationProperties`。连接参数全部经编程式传入：

- `ClickHouseEngine / ClickHouseReactorEngine`：`addDataSource(host, port, database, username, password)` 或 `DataSourceOptions`（含隧道）；
- `ClickHouseSeriesEngine`：SPI `Properties` 的 `url / username / password / database / table`；
- `ClickHouseActiveCollector`：SPI `Properties` 的 `url / username / password / database / cursor-column / poll-interval-ms / batch-size`。

HikariCP 连接池大小在引擎中固定为 `10`，未开放为配置项。ClickHouse 方言参数（驱动类 `com.clickhouse.jdbc.ClickHouseDriver` 等）由 `utils-support-datasource-starter` 的 `META-INF/dialect-env/clickhouse.env` 提供，不属于本模块。

---

## 5. SPI 扩展点

### 5.1 本模块注册的扩展（被框架消费）

| 扩展点接口 | 登记文件（`META-INF/extensions/`） | 扩展键 → 实现 |
| --- | --- | --- |
| `com.chua.common.support.lang.datasource.engine.Engine` | 同名文件 | `clickhouse` → `com.chua.clickhouse.support.engine.ClickHouseEngine` |
| `com.chua.datasource.support.engine.ReactorEngine` | 同名文件 | `clickhouse` → `com.chua.clickhouse.support.engine.ClickHouseReactorEngine` |
| `com.chua.common.support.lang.datasource.flyway.ScriptConverter` | 同名文件 | `clickhouse` → `com.chua.clickhouse.support.flyway.ClickHouseScriptConverter` |
| `com.chua.common.support.lang.datasource.series.SeriesEngine` | 同名文件 | `clickhouse` → `com.chua.clickhouse.support.engine.ClickHouseSeriesEngine` |
| `com.chua.datalake.support.spi.collection.ActiveCollector` | 同名文件 | `clickhouse` → `com.chua.clickhouse.support.collector.ClickHouseActiveCollector` |

### 5.2 本模块消费的外部 SPI

| SPI | 提供方 | 在本模块中的作用 |
| --- | --- | --- |
| `Dialect`（键 `clickhouse` / `clickhouse20`） | `utils-support-datasource-starter` | `ClickHouseEngine` 经 `Dialect.require("clickhouse")` 取方言；`ClickHouseDialect` 对应 ClickHouse 22.x+，`ClickHouse20Dialect` 对应 20.x（旧版 yandex 驱动） |
| `Flyway` / `MetaData` / `DdlProvider` / `UserManager` / `IndexManager` / `PermissionManager` / `EngineInterceptor` | 各实现模块 | 继承自 `JdbcEngine` 的能力入口，按当前方言协议 `clickhouse` 查找；本模块未为 clickhouse 注册这些扩展，未命中时走引擎默认回退（`user()` / `index()` / `permission()` 返回 `null`） |

---

## 6. 构建与依赖

### 6.1 依赖清单（见本模块 `pom.xml`）

| 依赖 | 版本 | Scope | 用途 |
| --- | --- | --- | --- |
| `com.chua:utils-support-datasource-starter` | 随版本链 | `provided` | `JdbcEngine` / `JdbcReactorEngine` 基类、`Dialect`、Flyway 基础设施 |
| `com.zaxxer:HikariCP` | 由父 POM 管理 | compile | 同步引擎连接池 |
| `io.projectreactor:reactor-core` | 由父 POM 管理 | compile | 响应式引擎（`Flux` / `Mono`），随核心 starter 传递给宿主应用 |
| `com.clickhouse:clickhouse-r2dbc` | `0.6.0` | runtime | R2DBC 驱动，运行时经 SPI 被 `JdbcReactorEngine` 发现 |
| `com.clickhouse:clickhouse-jdbc` | `0.6.0` | runtime | JDBC 驱动 |
| `com.chua:utils-support-datalake-sink-starter` | 随版本链 | `optional` | `ActiveCollector` / `DataHandler` 契约与 `DataEnvelope` 模型；可选能力，datalake 宿主显式声明 |
| `org.junit.jupiter:junit-jupiter` | 由 BOM 托管 | test | 时序引擎与主动采集器的门户测试 |
| `com.h2database:h2` | 由 BOM 托管 | test | 主动采集器用真实 H2 内存库自证轮询链路（本机无 ClickHouse） |

### 6.2 编译验证

```bash
# 在 utils-support-parent-starter 仓库根执行
mvn -o -q compile -DskipTests

# 仅构建本模块（连同上游依赖）
mvn -o -q compile -DskipTests -pl utils-support-datasource-parent/utils-support-clickhouse-starter -am
```

---

## 7. 边界：这些能力不在本模块

| 能力 | 实际位置 |
| --- | --- |
| ClickHouse 方言及环境配置（`ClickHouseDialect`、`ClickHouse20Dialect`、`META-INF/dialect-env/clickhouse.env`） | `utils-support-datasource-starter` |
| 引擎基类与查询体系（`JdbcEngine`、`JdbcReactorEngine`、Lambda 包装器、`SqlExecutor`、`EngineDataSource`、`DataSourceOptions`） | `utils-support-datasource-starter` / `utils-support-common-starter` |
| SPI 接口定义（`Engine`、`ReactorEngine`、`ScriptConverter`、`Dialect`） | `utils-support-common-starter` / `utils-support-datasource-starter` |
| 多数据源联邦查询（`DataSourceConversion`，如 Calcite） | `utils-support-calcite-starter` |
| Spring Boot 自动装配、application 配置键 | 无（本模块是纯 SPI 扩展，见第 4 节） |
| 连接池参数调优 | 仅 `maximumPoolSize=10` 写死在源码中，其余 Hikari 参数未开放 |
| clickhouse 专属 `MetaData` / `UserManager` / `IndexManager` / `PermissionManager` 实现 | 本模块未提供；按协议查找未命中时走默认回退或返回 `null` |
| `KvEngine`（键值存储） | 本模块**不提供**：`incr` 的原子性与 TTL 在分析型存储上语义打折，需要 KV 时用 `utils-support-redis-starter` / `rocksdb` / `chronicle` |
| 时序引擎的 monitor 装配、时序保留期策略 | `spring-api-support-common-monitor-starter`（`SeriesEngineConfiguration` / `MonitorTimeseriesProperties`） |
| datalake 管线的装配与管理器（`DataHandler` 实现、`ActiveCollector` 的启动编排） | datalake 服务端 / 宿主应用；本模块只提供 `ActiveCollector` 实现 |
| ClickHouse 真实链路验收（时序读写、主动采集） | 本机无 ClickHouse 实例，属**未实测**；单测只用 H2 承载同一套游标 SQL |
