# utils-support-sonnetdb-starter

> SonnetDB 单节点多模型数据库的 Java 接入：SQL 走 HTTP 数据面 `POST /v1/db/{db}/sql`（NDJSON 流），时序写入走 InfluxDB 兼容的 `POST /write` 行协议，大批量写入可走二进制帧 `/v1/frame`，并封装远程轻事务；提供 SPI 别名 `sonnetdb` 的 `Engine`（通用读写）与 `SeriesEngine`（时序点/曲线/保留期）实现，以及独立 HTTP 客户端 `SonnetdbClient`。
>
> 版本：`4.0.0.51`｜JDK：`25`（根 POM `java.version=25`）｜包名：`com.chua.sonnetdb.support`

---

## 目录

- [1. 模块定位](#1-模块定位)
- [2. 常用能力速查](#2-常用能力速查)
- [3. 快速开始](#3-快速开始)
- [4. 配置项](#4-配置项)
- [5. 实现机制](#5-实现机制)
- [6. SPI 扩展点](#6-spi-扩展点)
- [7. 构建与依赖](#7-构建与依赖)
- [8. 边界：这些能力不在本模块](#8-边界这些能力不在本模块)

---

## 1. 模块定位

### 1.1 Maven 坐标

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-sonnetdb-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

### 1.2 它是什么 / 不是什么

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 实现 | `Engine` SPI（`SonnetdbEngine`）与 `SeriesEngine` SPI（`SonnetdbSeriesEngine`），均 `@Spi("sonnetdb")`；以及 HTTP 客户端 `SonnetdbClient` | 不是 SonnetDB 服务端，不含安装、部署、备份与运维能力 |
| 查询 | HTTP `POST /v1/db/{db}/sql` 执行 SQL，按 `application/x-ndjson` 流式解析 | 不是 JDBC 驱动，不需要（也不存在）SonnetDB JDBC 驱动 |
| 写入 | 同一 SQL 通道的 `INSERT/UPDATE/DELETE/DDL`、InfluxDB 兼容的行协议 `/write`，以及二进制帧 `/v1/frame`（写/DDL） | 不含 `RETURNING`、存储过程与多结果集 |
| 依赖 | 只依赖 `utils-support-common-starter`，`utils-support-datasource-starter` 为 provided | 不依赖 Spring，不提供自动装配，不引入三方 HTTP 客户端 |

**判断口径**：需要 SonnetDB 参与统一 `Engine` 读写（Lambda ORM 或原生 SQL）时用 `Engine.create("sonnetdb")`；只需要发 SQL / 行协议、不想引入引擎抽象时直接用 `SonnetdbClient`。

---

## 2. 常用能力速查

| 需求 | 入口 | 说明 |
| --- | --- | --- |
| 创建引擎 | `Engine.create("sonnetdb")` | SPI 别名 `sonnetdb`；返回未注册数据源的实例 |
| 注册数据源 | `engine.addDataSource("default", SonnetdbSettings.of(url, db, token))` | 也接受 `EngineDataSource<String>`，地址可带库路径与 `?token=` |
| 注册（便捷） | `new SonnetdbEngine(SonnetdbSettings.of("http://127.0.0.1:5080/metrics"))` | 构造即注册 `default` 数据源 |
| 建库 | `engine.createDatabase("metrics")` | 返回 true 本次新建 / false 已存在；需 admin 权限 |
| 存活检查 | `engine.ping()` | `GET /healthz/live`；只代表进程与 HTTP 管线有响应 |
| Lambda 查询 | `engine.query(Item.class).eq(Item::getId, 7).list()` | WHERE 条件按列名下推，`?` 占位内联为字面量 |
| 物理分页 | `engine.query(Item.class).page(2, 10)` | `SELECT COUNT(*)` + `LIMIT/OFFSET` 下推，不全表加载 |
| 实体写入 | `engine.store("items", List.of(entity))` | 生成多行 `INSERT`；列名取注解或驼峰转下划线 |
| 更新 / 删除 | `engine.update(Item.class).set(...).eq(...).update()` / `engine.delete(Item.class).eq(...).remove()` | 生成真实 `UPDATE` / `DELETE`，返回受影响行数 |
| 原生 SQL | `engine.querySql(sql, params)` / `engine.executeSql(sql, params)` | 查询返回 `List<Map<String,Object>>` |
| 行协议写入 | `engine.writeLineProtocol(lines, "ms")` | InfluxDB 兼容 `POST /write?db=&precision=`，成功 204 |
| 二进制帧写入 | `client.executeFrame(sql, params)` | `POST /v1/frame`（service=3/op=Execute），只传真二进制参数；写/DDL 专用 |
| 轻事务 | `client.beginTransaction(SonnetdbIsolation.SERIALIZABLE)` | `sql/execute/commit/rollback/refreshState`，终态 204 |
| 时序点写入（SeriesEngine） | `ServiceProvider.of(SeriesEngine.class).getNewExtension("sonnetdb", props)` | measurement=`target`、tag=`monitor_id`、field=指标名，行协议写入 |
| 均值曲线 / 指标发现 / 保留期 | `seriesPoint.series(target, monitorId, metric, hours, "5m")` · `.metrics(...)` · `.purge(...)` | SQL 查询 + 统一窗口降采样；保留期按时间点整行删除 |
| 客户端直用 | `SonnetdbClient.of(settings).sql("SELECT 1")` | 返回 `SonnetdbSqlResult`（列 + 行 + 影响行数） |
| 释放资源 | `engine.close()` / `client.close()` | 关闭 HTTP 客户端；关闭后拒绝后续请求 |

---

## 3. 快速开始

### 1. 添加依赖

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-sonnetdb-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

### 2. 通过 SPI 获取引擎并读写

```java
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.sonnetdb.support.client.SonnetdbSettings;

Engine engine = Engine.create("sonnetdb");
// 地址带库路径即等价于 database=metrics；token 是服务端首次安装时生成的静态 Bearer token
engine.addDataSource("default", SonnetdbSettings.of("http://127.0.0.1:5080/metrics", null, "your-token"));

// 建库（库已存在返回 false）
engine.createDatabase("metrics");

// 原生 SQL：DDL 与写入都走同一通道（示例取自 SonnetDB 官方入门文档）
engine.executeSql("CREATE MEASUREMENT cpu (host TAG, usage FIELD FLOAT)");
engine.executeSql("INSERT INTO cpu (time, host, usage) VALUES (?, ?, ?)", 1713676800000L, "server-01", 0.71);

// 查询
List<Map<String, Object>> rows = engine.querySql("SELECT time, host, usage FROM cpu WHERE host = ?", "server-01");

engine.close();
```

### 3. 时序数据：行协议

```java
engine.writeLineProtocol("cpu,host=server-01 usage=0.71 1713676800000", "ms");
```

`precision` 支持 `n/ns/u/us/ms/s`；运行期缺省是纳秒（InfluxDB 行为），写毫秒时间戳时务必显式传 `ms`。

### 4. 集群/远程部署

```java
SonnetdbSettings settings = new SonnetdbSettings(
    "https://sonnetdb.example.com",   // 地址
    "metrics",                        // 库
    null,                             // token
    "admin", "password",              // 用户名非空即走 HTTP Basic（优先于 token）
    Duration.ofSeconds(10),           // 建连超时
    Duration.ofSeconds(60));          // 单请求超时
```

---

## 4. 配置项

`SonnetdbSettings` 是唯一配置载体（record，不可变）：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `url` | 是 | 服务端地址，如 `http://127.0.0.1:5080`；未写协议补 `http://`，末尾 `/` 会被去除；路径首段视为数据库名并在归一化时剥离 |
| `database` | 视调用 | SQL 数据面按库寻址；未显式给出时取 URL 路径首段。管理类调用（`ping` / `createDatabase`）不需要库 |
| `token` | 否 | 静态 Bearer token（`Authorization: Bearer <token>`） |
| `username` / `password` | 否 | HTTP Basic；`username` 非空时覆盖 token（与 SonnetDB 官方客户端一致） |
| `connectTimeout` | 否 | 建连超时，缺省 5 秒 |
| `requestTimeout` | 否 | 单请求超时，缺省 30 秒 |

`EngineDataSource` 路径下的等价写法：

```text
http://127.0.0.1:5080/metrics            → base=http://127.0.0.1:5080, database=metrics
http://127.0.0.1:5080/metrics?token=abc  → 同上，token=abc
```

`username()` / `password()` 取自数据源封装，走 Basic 鉴权。

---

## 5. 实现机制

### 5.1 线协议

| 用途 | 方法 | 地址 | 关键约定 |
| --- | --- | --- | --- |
| SQL | `POST` | `/v1/db/{db}/sql` | 请求体 `{"sql":"..."}`；响应 `application/x-ndjson` |
| 建库 | `POST` | `/v1/db` | 请求体 `{"name":"..."}`；201 新建、200 已存在、403 非 admin |
| 行协议 | `POST` | `/write?db={db}&precision={p}` | 成功 204；错误体 `{"error","message"}` |
| 存活 | `GET` | `/healthz/live` | 2xx 视为存活 |

NDJSON 三段结构（来自 SonnetDB Server 源码与官方文档）：

```text
{"type":"meta","columns":["id","item_name"],"columnTypes":[...],"columnSchemas":[...]}
[1,"pump"]
[2,null]
{"type":"end","rowCount":2,"recordsAffected":-1,"elapsedMilliseconds":1.5,"truncated":false}
```

- 非 SELECT 语句：`meta.columns` 为空，影响行数只在 `end.recordsAffected`。
- 错误可能出现在 HTTP 非 2xx 的 JSON 体，也可能以 `{"error":"...","message":"..."}` 行出现在 200 流中间；
  两种都映射为 `SonnetdbException`（带 `statusCode` 与 `errorCode`）。
- 缺少 `end` 行或 `rowCount` 与实际行数不一致一律判失败（`incomplete_result`），不把截断响应当成功。

### 5.2 参数与标识符

- 服务端线协议只接受 SQL 字符串，**没有服务端参数绑定**；`?` 占位在客户端按字面量安全内联
  （字符串单引号转义、时间转毫秒、二进制转 Base64），与 SonnetDB 官方 ADO 远程模式一致。
- 表名取实体注解或类名驼峰转下划线；列名取实体注解或字段驼峰转下划线；标识符经 `SqlName` 白名单校验后拼接，不加引号（SonnetDB 未加引号的标识符大小写不敏感）。
- 已知限制：SQL 字符串字面量里出现 `?` 会被当成占位符；多语句脚本（`;` 分隔）不在本模块拆分，一条调用只发一条语句。

### 5.3 ORM 行为

- `query(Class)` / `page()`：WHERE、投影列、`GROUP BY`、`HAVING`、`ORDER BY`、`LIMIT/OFFSET` 全部下推；
  `page(n, ps)` 先 `SELECT COUNT(*)` 再取当前页，不做全表加载。
- `insert` / `insertBatch` / `store`：生成多行 `INSERT INTO ... (列...) VALUES (?, ?), (?, ?)`；`store` 的表名即调用方传入的 `name`。
- `update` / `delete`：生成真实 `UPDATE` / `DELETE`；影响行数取服务端 `recordsAffected`，DDL 与未回报语句按 0 处理，不伪造行数。
- 结果行映射统一走 `EntityFieldMapper`（注解列名优先，其次宽松列名匹配），不另写一套字段映射。

### 5.4 二进制帧（Frame Protocol v1）

`SonnetdbClient#executeFrame(sql, params)` 走 `POST /v1/frame`（`Content-Type: application/x-sonnetdb-frame`），
信封 12 字节 little-endian：`u32 payloadLength` + `u8 version=1` + `u8 service=3(SQL)` + `u8 op=2(Execute)` +
`u8 flags`（0 请求 / 1 Response / 3 Response|Error）+ `u32 streamId`；payload 为
`u8 executeVersion=1` + `varstr db` + `varstr sql` + `varuint 参数数` + 每个
`varstr name(空=位置参数)` + `u8 kind` + `u8 hasValue` + 值。

- 成功响应 10 字节：`u8 version=1` + `i64 recordsAffected` + `u8 outcome=1`（已提交）；
  错误帧（HTTP 仍 200）payload 为 `varstr code` + `varstr message`，本模块统一抛 `SonnetdbException`。
- 该 op 在服务端只接受关系表写入与 DDL（`CREATE/DROP/INSERT/UPDATE/DELETE`，无 `RETURNING`）；
  只读查询会回 `unsupported_capability`，请走 REST NDJSON。
- 参数按 Java 类型推断：`Long/Integer → Int64`、`Double/Float → Float64`、`Boolean`、`String`、
  `byte[] → Blob`、`null → NULL`；时间/Decimal/向量需精确类型时改走 REST 字面量内联。
- **传输（真实服务端实测，2026-12-17）**：SQL Execute 帧**要求真实 HTTP/2**——明文 `5080`（HTTP/1.1）会被服务端以
  `unsupported_transport`（"SQL Execute Frame 要求真实 HTTP/2"）拒绝，h2c 口 `5081` 或 TLS/ALPN 端点才行。
  JDK `HttpClient` 只在 TLS 下协商 h2、不支持明文 h2c，因此 `executeFrame` 必须把 `baseUrl` 指向 HTTPS(ALPN h2) 端点；
  指向明文地址时如实抛服务端错误，**不静默回落 REST**（与官方 `frame-http2` 契约一致）。
  编解码器本身已用真实 5081 h2c 回放验证（DDL/参数化 INSERT/错误帧均正确），见模块验收报告。

### 5.5 轻事务会话

`SonnetdbClient#beginTransaction(isolation)` → `POST /v1/db/{db}/sql/transactions`（头
`X-SonnetDB-Isolation-Level: read_committed|serializable`，响应 `{id, isolationLevel}`）；
事务内语句 `POST .../transactions/{id}/sql`（NDJSON，与普通 SQL 同形）；终态
`POST .../commit|rollback`（成功 204）、状态 `GET .../transactions/{id}` → `{state}`。

- 事务句柄 `SonnetdbTransaction` 提供 `sql/execute/commit/rollback/refreshState/state`；
  本地已终态时 commit/rollback 幂等；`close()` 在仍 active 时尽力 rollback（失败只告警）。
- 服务端边界：只覆盖同库多张关系表的 DML 与受支持 DDL；measurement/文档写入、嵌套与跨库事务不支持；
  `serializable` 是乐观提交校验（冲突 `table_serialization_conflict`，需重新 BEGIN），不是 MVCC 快照。
- 连接会话（`/sql/sessions`）未封装：服务端在缺该头时按无会话处理，轻事务不需要它。

---

## 6. SPI 扩展点

| SPI | 别名 | 实现 | 索引 |
| --- | --- | --- | --- |
| `com.chua.common.support.lang.datasource.engine.Engine` | `sonnetdb` | `com.chua.sonnetdb.support.engine.SonnetdbEngine` | `META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine` |
| `com.chua.common.support.lang.datasource.series.SeriesEngine` | `sonnetdb` | `com.chua.sonnetdb.support.engine.SonnetdbSeriesEngine` | `META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine` |

```java
Engine engine = Engine.create("sonnetdb");                 // = ServiceProvider.of(Engine.class).getExtension("sonnetdb")

Properties props = new Properties();
props.setProperty("url", "http://127.0.0.1:5080/metrics"); // 路径首段即库名
props.setProperty("token", "your-token");
SeriesEngine series = ServiceProvider.of(SeriesEngine.class).getNewExtension("sonnetdb", props);
series.writePoint("ms_monitor_metric_cpu", 1L, "cpu_usage", 25.5, System.currentTimeMillis());
List<List<Object>> curve = series.series("ms_monitor_metric_cpu", 1L, "cpu_usage", 1, "5m");
```

`SeriesEngine` 有构造参数（配置 / 连接），因此门户是 `getNewExtension(name, props)`；`getExtension(name)` 只适用于无参实现。

SPI 名经框架规范化为大写，`getExtension("SONNETDB")` 与 `getExtension("sonnetdb")` 等价。

---

## 7. 构建与依赖

```bash
mvn -o -pl utils-support-datasource-parent/utils-support-sonnetdb-starter -am compile -DskipTests
```

| 依赖 | 来源 | 用途 |
| --- | --- | --- |
| `utils-support-common-starter` | 本模块声明（compile） | `Engine` / `EngineDataSource` / `SqlExecutor` 契约，`Json` 树 API，`Wraps` / `SqlName` / `Converter` |
| `utils-support-datasource-starter` | 本模块声明（provided） | `AbstractEngine`、`EntityFieldMapper`；由宿主或上层提供 |
| `org.junit.jupiter:junit-jupiter` | 本模块声明（test） | 门户测试 |

不引入 Jackson（复用 common 的 `Json`）、不引入 JDBC 驱动、不引入 HTTP 客户端（JDK `java.net.http`）。

---

## 8. 边界：这些能力不在本模块

- **其它数据模型**：KV、JSON 文档、全文、向量、对象存储、SonnetMQ、Graph Beta 的专用客户端不在此模块；需要时按 SonnetDB 官方 API 直接调用。
- **Frame 的传输与协议边界**：`/v1/frame` 已实现并验证编解码，但服务端 SQL Execute **要求真实 HTTP/2**；JDK `HttpClient`
  明文不支持 h2c，因此对默认 `http://…:5080` 调用 `executeFrame` 会如实抛 `unsupported_transport`（不静默回落），
  需要 TLS/ALPN 的 HTTPS 端点才能用 Java 走帧；h2c `5081` 可用 Node/其它 h2 客户端访问。
- **未封装的能力**：`RETURNING`、存储过程、多结果集、多语句脚本（`/sql/batch`）、连接会话（`/sql/sessions`）、
  `sql/transactions/{id}/sql/batch` 的 DML 批次协议；需要时按 SonnetDB 官方端点自行调用。
- **连接池与重试**：每次调用直接用 JDK `HttpClient` 的共享连接池；不做业务重试（写操作重试可能重复提交）。
- **真实服务端已验收（2026-12-17，SonnetDB 5.2.0 Windows bundle）**：REST/Engine/Series/事务 16/16、Frame（5081 h2c）DDL+参数化 INSERT+错误帧 3/3、Studio 逐控件 31/31，证据 `D:\ch\验收报告\07-平台能力\SonnetDB 数据接入\`；未覆盖项为连接会话 `/sql/sessions` 与 Frame 的 Java 明文 h2c 传输（见 §5.4）。
