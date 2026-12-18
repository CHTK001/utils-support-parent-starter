模块：utils-support-datatask-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datatask-parent｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：utils-support-datatask-parent 聚合模块（utils-support-parent-starter/utils-support-datatask-parent），聚合 8 个子模块
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 utils-support-flow-starter | 支持 | 构建清单 modules/workspaces：utils-support-flow-starter |
| 聚合子模块 utils-support-retry-starter | 支持 | 构建清单 modules/workspaces：utils-support-retry-starter |
| 聚合子模块 utils-support-asynctask-starter | 支持 | 构建清单 modules/workspaces：utils-support-asynctask-starter |
| 聚合子模块 utils-support-quartz-starter | 支持 | 构建清单 modules/workspaces：utils-support-quartz-starter |
| 聚合子模块 utils-support-datasync-agent-starter | 支持 | 构建清单 modules/workspaces：utils-support-datasync-agent-starter |
| 聚合子模块 utils-support-datasync-starter | 支持 | 构建清单 modules/workspaces：utils-support-datasync-starter |
| 聚合子模块 utils-support-datasearch-starter | 支持 | 构建清单 modules/workspaces：utils-support-datasearch-starter |
| 聚合子模块 utils-support-ueba-starter | 支持 | 构建清单 modules/workspaces：utils-support-ueba-starter |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-datatask-parent | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

- ~~按用户要求删除子模块 `utils-support-datasearch-sms-jiemahao-starter`~~（2026-12-17，证据：`<modules>` 与根 POM `dependencyManagement` 条目已移除；模块目录、根目录 `META-INF` 解包副本已删；全仓 `mvn -o -q validate` EXIT=0、`utils-support-datasearch-starter` `compile` EXIT=0；残留引用仅历史审计文档）

- ~~按用户要求把 `utils-support-collapse-starter` 合并回 `utils-support-common-starter` 并删除模块~~（2026-12-18，证据：两个实现类已移入 `utils-support-common-starter` 的 `com.chua.common.support.concurrent.collapse.provider`，SPI 索引改为 `META-INF/extensions/com.chua.common.support.concurrent.collapse.CollapseExecutorFactory`（`collapse=…DefaultCollapseExecutorFactory`）；本 POM `<modules>` 已移除该模块、模块目录已删；`utils-support-common-starter` `mvn -o -q clean compile` EXIT=0，SPI 探针 `FACTORY=…provider.DefaultCollapseExecutorFactory / NAMES=[COLLAPSE] / RESULT=OK`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：未识别到显式入口类（见 §2 扫描范围）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 0 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
