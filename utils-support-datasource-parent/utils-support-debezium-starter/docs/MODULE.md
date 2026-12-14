模块：utils-support-debezium-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Debezium CDC 集成，基于 Debezium Engine（utils-support-debezium-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.directory.PolledDirectory、com.chua.datalake.support.spi.collection.PassiveCollector；消费 SPI：com.chua.datasource.support.config.debezium.DebeziumConnectorConfig、com.chua.datasource.support.config.debezium.DebeziumEnvironmentSetup
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.directory.PolledDirectory（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.collection.PassiveCollector（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.directory.PolledDirectory | debezium | com.chua.debezium.support.directory.DebeziumPolledDirectory | utils-support-debezium-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.PassiveCollector | debezium | com.chua.debezium.support.collector.DebeziumPassiveCollector | utils-support-debezium-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.config.debezium.DebeziumConnectorConfig | - | -（消费） | utils-support-debezium-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter/src/main/java/com/chua/debezium/support/directory/DebeziumPolledDirectory.java |
| com.chua.datasource.support.config.debezium.DebeziumEnvironmentSetup | - | -（消费） | utils-support-debezium-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datasource-parent/utils-support-debezium-starter/src/main/java/com/chua/debezium/support/directory/DebeziumPolledDirectory.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：PassiveCollector 契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）
- ~~依赖瘦身：Oracle 连接器降为 provided，MySQL/PostgreSQL/SQLServer 改显式 runtime~~（2026-12-14，证据：源码仅以字符串类名引用 OracleConnector（DebeziumConnectorDefaults:248），其 compile 传递的 infinispan-component-annotations 与 protostream-processor 本地仓无 jar；重装后 datapool `mvn -o compile` BUILD SUCCESS 且 `dependency:tree -Dincludes=org.infinispan` 零命中；需要 Oracle CDC 的部署壳须以 runtime 显著式声明 debezium-connector-oracle 并补齐 Infinispan）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：DebeziumPassiveCollector、DebeziumPolledDirectory
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
