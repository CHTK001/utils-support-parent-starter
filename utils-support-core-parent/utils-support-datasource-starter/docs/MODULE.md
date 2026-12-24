模块：utils-support-datasource-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-datasource-starter｜构建：pom.xml｜最后更新：2026-12-24

## 1. 模块说明

- 一句话定位：数据源与数据库引擎核心模块，提供 Engine/JdbcEngine、方言、Schema/DDL、CSV 直灌、集群管理、JSON→SQL 编译门户与 SQL↔CQL/GQL 双向转换器。
- 依赖方向：依赖 `utils-support-common-starter`；被 spring 层与上层业务模块依赖；不依赖 native/resource/models 制品。
- 边界：归本模块——JDBC/文件/内存等引擎、实体注解映射（MyBatis-Plus `@TableName/@TableId/@TableField` 优先，utils `@TableName/@ColumnIgnore` 次之）、JSON→SQL 协议编译、SQL↔CQL/GQL 双向转换；不归本模块——业务表规则与鉴权。
- 装配入口：SPI 索引 `META-INF/extensions`；JSON→SQL SPI 契约 `com.chua.datasource.support.jsonsql.JsonSqlMapping`（别名 `entity`，实现 `EntityJsonSqlMapping`），直接复用 `EntityFieldMapper` / `AbstractEngine.resolveTableName`。
- 协作契约：JSON→SQL 通过 `JsonSqlCompiler.compile(json, mapping, operation)` 产出 `JsonSqlPlan(statement, invocation)`；执行只使用参数化 `SqlInvocation`。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| JSON→SQL 编译门户（单表 SELECT/COUNT/INSERT/UPDATE/DELETE、数组 IN、区间 `[1 TO 10]`、含 `%` LIKE、`!` 统一否定、排序 `-id,+name`、分页、白名单函数、JOIN `>|<|<>|><`、子查询 `$query` / `$ref` / exists） | 支持 | `com.chua.datasource.support.jsonsql.JsonSqlCompiler`；`JsonSqlCompilerPortalTest` 7/7（含 H2 真实执行与拒绝语义） |
| MyBatis 注解映射（逻辑名→物理表名/列名） | 支持 | `EntityJsonSqlMapping` 委托 `EntityFieldMapper` 与 `AbstractEngine.resolveTableName`；SPI `META-INF/extensions/com.chua.datasource.support.jsonsql.JsonSqlMapping` |
| SQL ↔ CQL（Cassandra）双向转换（`?` 参数化） | 支持 | `CqlTransferConnector`；`SqlTransferConnectors.of("cql")`；`CqlTransferConnectorTest` 4/4 |
| SQL ↔ GQL（ISO 图查询）双向转换（`$pN` 参数化） | 支持 | `GqlTransferConnector`；`SqlTransferConnectors.of("gql")`；`GqlTransferConnectorTest` 4/4 |
| AST 门户消费（CQL/GQL 反向经 common `AstParsers` 解析） | 支持 | `com.chua.common.support.lang.datasource.ast.AstParsers`；`CqlTransferConnectorTest` 4/4、`GqlTransferConnectorTest` 4/4 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.datasource.support.jsonsql.JsonSqlMapping | entity | com.chua.datasource.support.jsonsql.EntityJsonSqlMapping | utils-support-datasource-starter | 支持 | `@Spi("entity")` + `META-INF/extensions/com.chua.datasource.support.jsonsql.JsonSqlMapping`；`JsonSqlCompilerPortalTest#spiResolvesEntityMapping` |
| com.chua.common.support.lang.datasource.transfer.SqlTransferConnector | cql | com.chua.datasource.support.transfer.cql.CqlTransferConnector | utils-support-datasource-starter | 支持 | `@Spi("cql")` + `META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector`；`CqlTransferConnectorTest` 4/4 |
| com.chua.common.support.lang.datasource.transfer.SqlTransferConnector | gql | com.chua.datasource.support.transfer.gql.GqlTransferConnector | utils-support-datasource-starter | 支持 | `@Spi("gql")` + `META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector`；`GqlTransferConnectorTest` 4/4 |

## 4. 任务：已完成

- ~~JSON→SQL 协议设计与编译门户落地~~（2026-12-24，证据：`JsonSqlCompilerPortalTest` 7/7、`mvn -o -q compile -DskipTests` EXIT=0、编码 BOM=0/U+FFFD=0）
- ~~SQL↔CQL/GQL 双向转换器与 SPI 注册~~（2026-12-24，证据：`CqlTransferConnectorTest` 4/4 + `GqlTransferConnectorTest` 4/4、`mvn -o test` 15/15）
- ~~自有轻量 AST 迁至 common-starter + JSqlParser 默认实现，CQL/GQL 反向接入~~（2026-12-24，证据：common `AstParserPortalTest` 6/6、datasource `mvn -o test` 15/15）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- 标量子查询（`age > (SELECT AVG(age) ...)`）第一版未纳入，待用户确认范围。

## 7. 上下文说明（大任务后必更新）

- 入口：`JsonSqlCompiler.compile(String|Map, JsonSqlMapping, JsonSqlOperation)`。
- 协议要点：根仅一个逻辑表对象（`Table` 或 `Table[]`）；业务 JSON 不含 action/where/parameters；`@` 仅允许白名单控制项；JOIN 与子查询复用同一表对象结构；关联符号 `>`=LEFT、`<`=RIGHT、`<>`=INNER、`><`=FULL；UPDATE 以注解主键区分条件与 SET，无条件 UPDATE/DELETE 拒绝。
- 注解解析唯一权威：`EntityFieldMapper`（列名与忽略字段）+ `AbstractEngine.resolveTableName`（表名），不得在 JSON→SQL 侧另写 MyBatis 注解解析。
