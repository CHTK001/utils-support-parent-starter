模块：utils-support-mongodb-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-mongodb-starter｜构建：pom.xml｜最后更新：2026-12-21

## 1. 模块说明

- 一句话定位：MongoDB 官方驱动集成（utils-support-mongodb-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-mongodb-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 6 个接口（管理面、CDC、目录轮询、用户、集群、只读查询门户）
- 协作契约：提供 SPI：com.chua.datasource.support.middleware.mongodb.MongoManageProvider、com.chua.common.support.lang.datasource.engine.cdc.CdcEngine、com.chua.common.support.lang.directory.PolledDirectory、com.chua.datasource.support.user.UserManager、com.chua.datasource.support.cluster.ClusterManager、com.chua.mongodb.support.query.MongoQueryConnector；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.datasource.support.middleware.mongodb.MongoManageProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.mongodb.MongoManageProvider 索引（实现明细见 §3） |
| change stream 变更捕获（CdcEngine，副本集/分片集群） | 未实测 | 源码 com.chua.mongodb.support.cdc.MongoCdcEngine；真实服务端未接入，仅门户测试锁注册与失败语义 |
| 目录轮询（PolledDirectory，把 change stream 转目录事件） | 未实测 | 源码 com.chua.mongodb.support.directory.MongoPolledDirectory（输出 Debezium 兼容 JSON） |
| 用户管理（usersInfo/createUser/updateUser/grantRolesToUser/revokeRolesFromUser/dropUser） | 未实测 | 源码 com.chua.mongodb.support.user.MongoUserManager；需 MongoManageTarget 经 getNewExtension 传入 |
| 集群拓扑与主节点让位（replSetGetStatus / replSetStepDown） | 未实测 | 源码 com.chua.mongodb.support.cluster.MongoClusterManager；tasks() 恒空（MongoDB 无 DDL 队列） |
| 独立只读查询门户（find / findOne / count / countDocuments / aggregate） | 支持 | `MongoQueryConnector` 输出结构化 BSON filter/projection/sort/pipeline；拒绝 `$out` / `$merge`；`MongoQueryConnectorTest` 5/5、`MongoManageProviderTest` 7/7 |
| 慢查询 / 会话管理 / 索引管理 | 不支持 | MongoDB 无 MySQL 式 slow_log，会话用 currentOp 语义不同，索引 API 亦不同；未在本模块实现，避免给出半套契约 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.datasource.support.middleware.mongodb.MongoManageProvider | mongodb | com.chua.mongodb.support.manage.MongoManageProviderImpl | utils-support-mongodb-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.mongodb.MongoManageProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.engine.cdc.CdcEngine | mongodb | com.chua.mongodb.support.cdc.MongoCdcEngine | utils-support-mongodb-starter | 支持（注册；真实链路未实测） | META-INF/extensions/...cdc.CdcEngine 索引；MongoPortalTest 断言别名可解析、协议判定与空回调拒绝 |
| com.chua.common.support.lang.directory.PolledDirectory | mongodb | com.chua.mongodb.support.directory.MongoPolledDirectory | utils-support-mongodb-starter | 支持（注册；需 getNewExtension 带 listenPath + environment） | META-INF/extensions/...PolledDirectory 索引；构造参数与 DebeziumPolledDirectory 同口径 |
| com.chua.datasource.support.user.UserManager | mongodb | com.chua.mongodb.support.user.MongoUserManager | utils-support-mongodb-starter | 支持（注册；需 getNewExtension 带 MongoManageTarget） | META-INF/extensions/com.chua.datasource.support.user.UserManager 索引；MongoPortalTest 断言空用户名拒绝 |
| com.chua.datasource.support.cluster.ClusterManager | mongodb | com.chua.mongodb.support.cluster.MongoClusterManager | utils-support-mongodb-starter | 支持（注册；需 getNewExtension 带 MongoManageTarget） | META-INF/extensions/com.chua.datasource.support.cluster.ClusterManager 索引；MongoPortalTest 断言未知动作拒绝、tasks() 为空表 |
| com.chua.mongodb.support.query.MongoQueryConnector | mongodb | com.chua.mongodb.support.query.DefaultMongoQueryConnector | utils-support-mongodb-starter | 支持 | META-INF/extensions/com.chua.mongodb.support.query.MongoQueryConnector；`MongoQueryConnectorTest` 5/5 与 `MongoManageProviderTest` 7/7 覆盖 SPI、find BSON 参数、aggregate 阶段、只读写阶段拒绝与可读异常 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~补 MongoDB 的 CDC / 目录轮询 / 用户 / 集群四个能力（SPI 别名均为 mongodb）~~（2026-12-19，证据：`mvn -o compile` EXIT=0；`MongoPortalTest` 4/4；索引 4 个文件已登记；真实服务端链路未实测）
- ~~MongoDB 独立只读查询门户及 BSON 结构化语句~~（2026-12-21，证据：`mvn -o -f pom.xml clean test -Dmaven.test.skip=false -DskipTests=false` BUILD SUCCESS，16 tests / 0 failures / 0 errors / 0 skipped；`mvn -o -f pom.xml clean compile -DskipTests` BUILD SUCCESS；语句结构化保存 BSON filter/projection/sort/pipeline，并通过防御性深拷贝隔离可变 Document）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实副本集上跑通 change stream：INSERT/UPDATE/DELETE 三条事件 + resume token 续读（需 MongoDB 副本集实例；当前环境无）
- `mongodb.before=when_available` 需 MongoDB 6.0+ 且集合开启 `changeStreamPreAndPostImages`，未实测；默认路径 `before` 只含 `documentKey`（主键）
- 会话管理（currentOp/killOp）与索引管理（createIndexes/dropIndexes）未实现：语义与 MySQL 版差异大，需先定契约再落实现

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：MongoManageProviderImpl（管理面与查询执行）、MongoQueryConnector / MongoQueryConnectors（只读查询解析门户）、MongoQueryStatement（结构化 BSON 语句）、MongoCdcEngine（change stream）、MongoPolledDirectory（目录语义封装）、MongoUserManager、MongoClusterManager
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；Mongo 查询在独立门户中保留 Mongo BSON 与聚合管道语义，不使用 SqlTransferConnector；语句只读白名单为 find/findOne/count/countDocuments/aggregate，pipeline 只读验证拒绝 `$out` / `$merge`，Document getter 返回深拷贝，执行层消费 parse 时已结构化的 pipeline 不重复解析；模块门户测试共 16/16（MongoPortalTest 4、MongoManageProviderTest 7、MongoQueryConnectorTest 5），真实 Mongo 服务链路未实测；直接依赖 1 个内部模块
- 易踩坑：① `getFullDocumentBeforeChange()` / `getDocumentKey()` 返回 **BsonDocument**，不能直接当 Document 用（要 `Document.parse(bson.toJson())`）；② 单机 mongod 不支持 change stream，`probe` 以 `hello.setName` / `msg=isdbgrid` 判定；③ 默认不请求 `fullDocumentBeforeChange`——旧版本服务端会拒绝未知选项，此时 UPDATE/DELETE 的 `before` 只有主键；④ 有构造参数的管理器（User/Cluster/PolledDirectory）只能 `getNewExtension(名字, 参数)` 取，`getExtension` 恒 null 属设计
- 最近一次大任务结论：2026-12-21 Mongo 只读查询门户与 BSON 结构化语句完成；模块 `clean test` 为 16/16（0 failures / 0 errors / 0 skipped），`clean compile` BUILD SUCCESS；覆盖 SPI 注册、find 参数、aggregate pipeline、`$out/$merge` 拒绝、可读异常与 BSON 防御性深拷贝；真实 MongoDB 链路仍未实测
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
