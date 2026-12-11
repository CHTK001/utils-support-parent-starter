# utils-support-tdengine-starter

> TDengine 时序数据库适配：`Engine`（继承 `JdbcEngine`）+ 方言，连接走 REST（`jdbc:TAOS-RS`）或 native（`jdbc:TAOS`）。
>
> 版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.tdengine.support`（子包 `engine`、`dialect`）

---

## 1. 定位

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 实现 | `Engine` SPI（`TdengineEngine`，`@Spi("tdengine")`）+ 方言（`TdengineDialect`） | 不是 TDengine 服务端，不含安装/运维 |
| 查询 | 复用 `JdbcEngine`：Lambda 查询、原生 SQL、物理分页、计数、元数据 | 不实现 TDengine 超级表（STABLE）/子表建模，也不做 ILP 写入 |
| 驱动 | **不在本模块声明**（驱动属部署决定，宿主以 `runtime` 引入 `com.taosdata.jdbc:taos-jdbcdriver`） | 不把驱动传递给所有消费方 |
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

## 3. 方言

| 项 | 值 |
| --- | --- |
| 标识符 | 反引号 `` ` `` |
| 分页 | 原生 `LIMIT n OFFSET m` |
| upsert | **不支持**（时序库按「同时间戳覆盖」写入，与 `ON DUPLICATE KEY`/`ON CONFLICT` 语义不同） |
| 自增 / 存储引擎子句 | 无 |
| 类型映射 | `TIMESTAMP`/`INT`/`BIGINT`/`FLOAT`/`DOUBLE`/`BOOL`/`NCHAR`/`VARBINARY`，`DATE`/`TIME` 落 `TIMESTAMP`，`DECIMAL` 落 `DOUBLE` |

驱动前缀在 `JdbcDriverUtils` 登记：`jdbc:TAOS-RS:` → `com.taosdata.jdbc.rs.RestfulDriver`，`jdbc:TAOS:` → `com.taosdata.jdbc.TSDBDriver`。

## 4. 边界

| 能力 | 现状 |
| --- | --- |
| `UPDATE` | TDengine 无标准 UPDATE；需按「同时间戳重新 INSERT」覆盖 |
| 超级表 / 子表（STABLE / USING） | 不建模，调用方自行用原生 SQL 建表 |
| ILP 批量写入 | 不支持（本模块只走 JDBC） |
| 驱动 | 部署侧提供；缺失时首次建连报 `No suitable driver`，编译与单测不受影响 |
| 真实链路 | **未实测**：本机无 TDengine 实例，建连/查询/分页未联调 |

## 5. 构建

```bash
mvn -o clean test -pl utils-support-datasource-parent/utils-support-tdengine-starter \
  -Dmaven.test.skip=false -DskipTests=false
```

门户测试 `TdengineEngineTest`（5/5）：SPI 可达、方言 env 属性、REST URL 拼接（默认端口/显式端口）、非法 URL 拒绝、驱动前缀识别。
