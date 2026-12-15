# utils-support-http-starter

HTTP 数据源适配：把一条**自研 SQL-over-HTTP 协议**包装成 `Engine`（SPI 别名 `http`）与 `java.sql.Driver` 双形态。查询、更新、删除、计数与批量全部下推到远端 SQL-over-HTTP 网关执行，本模块不内嵌数据库。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-http-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

- 依赖 `utils-support-common-starter`（`Json` / `ServiceProvider` / `Dialect` 门户）。
- `utils-support-datasource-starter`（`Engine` / `AbstractEngine` 基类）为 **provided**：由宿主提供，运行期必须存在，否则 `HttpEngine` 无法装配。

## 线缆协议

| 端点 | 方法 | 请求体 | 用途 |
| --- | --- | --- | --- |
| `{baseUrl}/query` | POST | `{"sql":"...","params":[...],"kind":"QUERY"}` | 查询 |
| `{baseUrl}/execute` | POST | `{"sql":"...","params":[...],"kind":"UPDATE"}` | 更新/删除 |
| `{baseUrl}/batch` | POST | `{"sql":"...","batchParams":[[...]],"kind":"BATCH"}` | 批量 |
| `{baseUrl}/meta` | GET | — | 元数据（协议可选，网关没实现时上层按不支持处理） |

响应信封：`{columns,rows,total,affectedRows,batchResults,error}`。

- 非 2xx 或 `error` 非空 → 抛 `HttpDataException`（带状态码与错误码），**不静默归零**。
- 查询失败重试 1 次（共 2 次尝试），写与批量**不盲重试**。
- 认证：`username` 非空时发 `x-oauth-token: <username>`；`password` 非空时发 `Authorization: Bearer <password>`。

## 数据源地址

`HttpEngine.addDataSource(name, url[, username, password])` 接受四种形态：

```
http://host:port/db
https://host:port/db
jdbc:http://host:port/db
jdbc:https://host:port/db
```

- 路径段作为 `database`（如 `/mydb`），`baseUrl` 只保留 `scheme://host:port`（去掉尾斜杠）。
- URL 查询参数可给 `user` / `password` / `timeoutMs`；显式入参优先于 URL 参数，`timeoutMs` 下限 1000。
- 非 http(s) 地址明确抛 `IllegalArgumentException`。

## 使用

```java
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.spi.ServiceProvider;

HttpEngine engine = (HttpEngine) ServiceProvider.of(Engine.class).getNewExtension("http");
engine.addDataSource("default", "http://127.0.0.1:18080/mydb", "user", "token");

List<Map<String, Object>> rows = engine.querySql("select id, name from t where age > ?", 18);
int updated = engine.executeSql("update t set age = ? where id = ?", 26, 9);
```

Lambda 包装器同样可用（`query(User.class).eq(...).page(2,2)`、`count`、`insert`、`batchSql`）；实体列名与表名按 `@TableName` / 字段名推导。

## 五层分工

| 层 | 类 | 职责 |
| --- | --- | --- |
| 参数 | `HttpDataParamterParser` | 解析数据源 URL、SQL 模板与绑定值，输出 `ParsedDataSource` / `ParsedSql`；不发请求 |
| 采集 | `HttpDataCollector` | 按 `ParsedSql` 调传输层并把响应交给解析器 |
| 传输 | `HttpDataTransfer` | 只发 HTTP、回传状态码与正文（含认证、超时、重试策略） |
| 解析 | `HttpDataParser` | 信封 → `ParsedResult`（columns/rows/total）；错误抛 `HttpDataException` |
| 转换 | `HttpDataConverter` | 绑定值转线缆类型、行值归一、行 → 实体 |

编排在 `HttpEngine`：拼 SQL 形状（SELECT/JOIN/GROUP BY/HAVING/ORDER BY）、计数、更新、删除、批量，不自己发 HTTP。

## 行为口径

- **方言固定 `mysql`**：分页按 `LIMIT n OFFSET m` 拼接，不按远端真实数据库选方言；远端若不是 MySQL 家族，需要网关自行兼容该语法。
- **游标分页不支持**：`mergedParams` 明确不带游标参数，keyset 翻页走调用方自拼谓词。
- **内存优先**：`store()` 写入过实体后，`getData(entityClass)` 非空会回落内存查询/分页（与 `JdbcEngine` 同口径，store 语义不被绕过）。
- **计数**：有 JOIN 且无 SELECT/GROUP BY 时用 `COUNT(*)` 直算，否则 `SELECT COUNT(*) FROM (子查询)`。
- 关闭后查询抛异常；`close()` 幂等。

## JDBC 适配

`HttpDriver`（`META-INF/services/java.sql.Driver`，静态块自注册）与 `HttpDataSource` 让标准 JDBC 代码直接可用：

```java
Connection conn = DriverManager.getConnection("jdbc:http://127.0.0.1:18080/mydb", props);
```

`acceptsURL` 认领 `http(s)://` 与 `jdbc:http(s)://`，其它地址返回 null / false。`HttpConnection` 实现 `java.sql.Connection` 的常用子集：自动提交开启时写操作直发；关闭自动提交后写语句先累积，`commit()` 才真正落网关，`rollback()` 丢弃队列。事务走显式的 begin/commit/rollback 请求，**网关不支持时抛 `SQLFeatureNotSupportedException`，不假成功**。其余未实现的 JDBC 方法按标准抛 `SQLFeatureNotSupportedException`。

## SPI 注册

```
META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine   http=com.chua.http.support.engine.HttpEngine
META-INF/services/java.sql.Driver                                          com.chua.http.support.jdbc.HttpDriver
```

## 验证

`HttpEnginePortalTest`（11 例，本机真实 HTTP 网关 + H2 后端，全链路不 mock）：

- 同一套 MySQL 风格 SQL 电池对照 `JdbcEngine` / `HttpEngine` / `FileEngine`（投影、别名、WHERE/NULL/BETWEEN/IN/LIKE、参数绑定、聚合、DISTINCT、ORDER BY + LIMIT/OFFSET、`queryPage`）；
- 写电池（insert/update/delete 回读）只在 jdbc 与 http 上跑；
- Lambda 查询/计数/分页、`insert` 与 `batchSql`；
- 坏表查询必须抛错、不得静默空结果；
- `HttpDriver` 四种地址认领、`DriverManager` 与 `HttpDataSource` 建连、预编译更新；
- URL 解析（含 `jdbc:https`、非法地址拒绝）；
- SPI 目录含大写 `HTTP` 且可实例化；`close` 幂等。

```bash
mvn -o test -pl utils-support-datasource-parent/utils-support-http-starter -Dmaven.test.skip=false -DskipTests=false -Dtest=HttpEnginePortalTest
```

## 边界

- **只定义协议、不提供网关**：远端必须实现 `/query`、`/execute`、`/batch` 与统一信封，否则整条链路不可用。
- 分页方言固定 MySQL；不支持 keyset 游标分页。
- JDBC 实现的是常用子集：事务要网关提供 begin/commit/rollback，否则显式抛不支持；可滚动结果集、Savepoint 回滚等高级特性未实现或按不支持抛出。
- 协议里没有加密与签名层，凭据以请求头明文下发；需要时由网关侧加 TLS 与鉴权策略。

## 构建

```bash
mvn -o -pl utils-support-datasource-parent/utils-support-http-starter -am compile -DskipTests
```

返回 [数据库与查询引擎分组](../README.md)。
