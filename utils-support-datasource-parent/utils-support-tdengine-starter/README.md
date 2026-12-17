# utils-support-tdengine-starter

> TDengine 时序数据库适配：`Engine`（继承 `JdbcEngine`）+ 方言 + `SeriesEngine`（Schemaless 写入/曲线/保留期）+ REST 客户端；连接走 REST（`jdbc:TAOS-RS`）或 native（`jdbc:TAOS`）。
>
> 版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.tdengine.support`（子包 `engine`、`dialect`、`client`）

---

## 1. 定位

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 实现 | `Engine` SPI（`TdengineEngine`）+ 方言（`TdengineDialect`）+ `SeriesEngine` SPI（`TdengineSeriesEngine`）+ REST 客户端（`TdengineClient`） | 不是 TDengine 服务端，不含安装/运维 |
| 查询 | `Engine` 复用 `JdbcEngine`；`SeriesEngine`/`Client` 走 taosAdapter REST（`/rest/sql`） | 不实现 TDengine 专属 DDL/流计算 |
| 写入 | `SeriesEngine#writePoint` 走 InfluxDB Schemaless（`/influxdb/v1/write`，自动建超级表/子表） | 不做多行批量 ILP 打包 |
| 驱动 | **不在本模块声明**（驱动属部署决定，宿主以 `runtime` 引入 `com.taosdata.jdbc:taos-jdbcdriver`）；REST 通道不需要驱动 | 不把驱动传递给所有消费方 |
| 方言 | `META-INF/dialect-env/tdengine.env`：反引号、`LIMIT n OFFSET m`、无通用 upsert | 不提供 TDengine 专属 DDL/流计算能力 |

## 2. 快速开始

```java
// 方式一：REST（推荐，无需本地客户端库）
TdengineEngine engine = (TdengineEngine) Engine.create("tdengine");
engine.addDataSource("default", "127.0.0.1", 6041, "monitor", "root", "taosdata");

// 方式二：直接给完整 URL（native 或自定义端口）
engine.addDataSource("native", "jdbc:TAOS://127.0.0.1:6030/monitor", "root", "taosdata");

// 之后与其它 JDBC 引擎用法一致
List<Metric> rows = engine.query(Metric.class).ge("ts", start).limit(100).list();
List<Map<String, Object>> raw = engine.querySql("SELECT ts, value FROM metric WHERE ts > ?", start);
engine.close();
```

- `addDataSource(name, host, port, db, user, pwd)`：端口传 `0` 时回落 REST 默认 **6041**，URL 为 `jdbc:TAOS-RS://host:port/db`；
- `addDataSource(name, jdbcUrl, user, pwd)`：仅接受 `jdbc:TAOS` 前缀，其它前缀直接拒绝；
- 连接池为 HikariCP（最大 10），`engine.close()` 释放。

## 3. REST 客户端与 SeriesEngine

```java
TdengineClient client = TdengineClient.of("http://127.0.0.1:6041", "monitor", "root", "taosdata");
client.ping();
List<Map<String, Object>> rows = client.query("SELECT ts, usage FROM cpu LIMIT 10");
int affected = client.update("INSERT INTO cpu (ts, usage) VALUES (now, 0.5)");
client.writeLineProtocol("cpu,monitor_id=7 usage=0.71 1713676800000", "ms");
client.close();

Properties props = new Properties();
props.setProperty("url", "http://127.0.0.1:6041");
props.setProperty("database", "monitor");
props.setProperty("username", "root");
props.setProperty("password", "taosdata");
SeriesEngine series = ServiceProvider.of(SeriesEngine.class).getNewExtension("tdengine", props);
series.writePoint("cpu", 7L, "usage", 0.71, System.currentTimeMillis());
List<List<Object>> curve = series.series("cpu", 7L, "usage", 1, "5m");
```

- **REST SQL**：`POST /rest/sql/{db}`（3.x 按库寻址）；3.x 响应 `code/column_meta/data/rows`，2.x `status/head/data/rows` 两种形状都解析；错误 `code/desc` 抛 `TdengineException`。
- **Schemaless 写入**：`POST /influxdb/v1/write?db=&precision=ms`；measurement=`target`、tag=`monitor_id`、指标名=数值 field，TDengine 自动建超级表/子表。
- **SeriesEngine**：`writePoint` 走 Schemaless；`metrics` 用 `SELECT * ... LIMIT 1` 的数值列发现指标；`series` 走时间列 + 窗口降采样；`purge` 为 `DELETE ... WHERE <时间列> < ?`（整行，`metricName` 仅校验）。**TDengine 3.x Schemaless 的时间列是 `_ts`（不是 `ts`），tag 落 `NCHAR`**，查询按字符串比较；REST 返回的 `_ts` 是 ISO-8601 字符串，模块内部转毫秒后降采样。
- `SeriesEngine` 有构造参数（配置），门户是 `getNewExtension(name, props)`。

## 4. 方言

| 项 | 值 |
| --- | --- |
| 标识符 | 反引号 `` ` `` |
| 分页 | 原生 `LIMIT n OFFSET m` |
| upsert | **不支持**（时序库按「同时间戳覆盖」写入，与 `ON DUPLICATE KEY`/`ON CONFLICT` 语义不同） |
| 自增 / 存储引擎子句 | 无 |
| 类型映射 | `TIMESTAMP`/`INT`/`BIGINT`/`FLOAT`/`DOUBLE`/`BOOL`/`NCHAR`/`VARBINARY`，`DATE`/`TIME` 落 `TIMESTAMP`，`DECIMAL` 落 `DOUBLE` |

驱动前缀在 `JdbcDriverUtils` 登记：`jdbc:TAOS-RS:` → `com.taosdata.jdbc.rs.RestfulDriver`，`jdbc:TAOS:` → `com.taosdata.jdbc.TSDBDriver`。

## 5. 边界

| 能力 | 现状 |
| --- | --- |
| `UPDATE` | TDengine 无标准 UPDATE；需按「同时间戳重新 INSERT」覆盖 |
| 超级表 / 子表（STABLE / USING） | JDBC 侧不建模；`SeriesEngine` 依赖 Schemaless 自动建表 |
| ILP 批量写入 | 仅 `SeriesEngine#writePoint` 单点 Schemaless 写入；批量 ILP 打包未做 |
| 驱动 | 部署侧提供；`Engine`（JDBC）缺失驱动时首次建连报 `No suitable driver`，REST 客户端/SeriesEngine 不受影响。TAOS-RS 驱动自身还需 `httpclient/httpcore/commons-logging/fastjson`（按驱动版本），宿主需一并提供 |
| 驱动上传（数据源中心「上传 jar」） | **单 jar 必须自包含**：该通道用「平台类加载器为父」的 `URLClassLoader` 隔离应用 classpath，因此需把 `slf4j-api` / `httpclient` / `httpcore` / `commons-logging` / `commons-codec` / `fastjson` 与驱动合并进一个 jar（示例脚本 `temp/tdengine-accept/build-fat-driver.ps1`，产物约 2.5 MB，单独作为唯一 classpath 实测可查 `SELECT COUNT(*)`）。只传驱动本体能在上传校验通过、建连时报 `ClassNotFoundException: org.apache.http.conn.HttpClientConnectionManager` |
| 真实链路 | **已实测**（2026-12-17，TDengine 3.3.5.0 @ `192.168.200.200:6041`）：模块探针 10/10（REST、SeriesEngine、TAOS-RS JDBC `querySql`）、容器重启后数据仍在、错误口令回 `code=855`；证据 `D:\ch\验收报告\07-平台能力\TDengine 数据接入\` |
| 浏览器验收 | taosExplorer 通道**不可用**：3.3 镜像首次使用强制「邮箱+验证码」注册（需 Explorer 配 SMTP 与联网），已截图记录注册页。**改走 monitor 数据源中心**（`#/datasource` → JDBC → 上传合并驱动 jar → 测试连接），通道条件已具备；2026-12-17 执行被 194 环境（monitor 重启循环 / 8848 属主轮换）阻塞，探针 `temp/tdengine-accept/probe/ui-datasource-accept.cjs` 已就绪 |

## 6. 构建

```bash
mvn -o clean test -pl utils-support-datasource-parent/utils-support-tdengine-starter \
  -Dmaven.test.skip=false -DskipTests=false
```

门户测试共 **34/34**：`TdengineEngineTest`（5/5，SPI/方言/URL/驱动前缀）、`TdengineClientTest`（14/14，3.x/2.x 响应解析、错误码与 HTTP 状态、影响行数、Schemaless 查询串与错误、健康检查、URL 归一化、关闭态）、`TdengineSeriesEngineTest`（15/15，SPI/Schemaless 点写入与 writeBatch/指标发现/曲线降采样（含 ISO 时间字符串）/歧义指标/hours 校验/purge/关闭态）。
