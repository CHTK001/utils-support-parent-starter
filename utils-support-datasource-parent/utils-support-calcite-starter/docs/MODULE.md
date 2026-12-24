模块：utils-support-calcite-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-calcite-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：utils-support-calcite-starter 模块（utils-support-parent-starter/utils-support-datasource-parent/utils-support-calcite-starter，pom 构建）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.datasource.support.datasource.DataSourceCreator、com.chua.datasource.support.engine.DataSourceConversion；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.datasource.support.datasource.DataSourceCreator（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.datasource.DataSourceCreator 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.engine.DataSourceConversion（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.engine.DataSourceConversion 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.datasource.support.datasource.DataSourceCreator | calcite | com.chua.calcite.support.datasource.CalciteDataSourceCreator | utils-support-calcite-starter | 支持 | META-INF/extensions/com.chua.datasource.support.datasource.DataSourceCreator 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.engine.DataSourceConversion | CALCITE | com.chua.calcite.support.conversion.CalciteDataSourceConversion | utils-support-calcite-starter | 支持 | META-INF/extensions/com.chua.datasource.support.engine.DataSourceConversion 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~按 2026-12-24 JUnit 功能结论红线清理弱用例~~（2026-12-24，证据：`DataSourceCreatorTest#emptyCreatorStillProducesUsableDataSource` 强化为经连接执行 `SELECT 1` 并断言返回单行值 1；`calciteCreatorIsRegistered` 改为 `unknownCreatorNameFallsBackToWorkingCalciteCreator`（未知名回落默认创建器后建虚拟表并查询回读 `ok`）；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-datasource-parent/utils-support-calcite-starter test -Dtest=DataSourceCreatorTest -Dmaven.test.skip=false -DskipTests=false`：Tests run: 5, Failures: 0, Errors: 0, Skipped: 0，与 `@Test` 5 一致）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：CalciteDataSourceConversion、CalciteDataSourceCreator
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
