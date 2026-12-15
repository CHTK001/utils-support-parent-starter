模块：utils-support-chronicle-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-chronicle-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Chronicle Queue 消息中间件集成（utils-support-chronicle-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-chronicle-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 2 个接口、2 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.concurrent.dispatcher.DispatcherProvider、com.chua.datalake.support.spi.collection.ActiveCollector；消费 SPI：com.chua.common.support.lang.datasource.kv.KvEngine、KvOperations
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.concurrent.dispatcher.DispatcherProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.collection.ActiveCollector（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.concurrent.dispatcher.DispatcherProvider | chronicle | com.chua.chronicle.support.dispatcher.ChronicleDispatcherProvider | utils-support-chronicle-starter | 支持 | META-INF/extensions/com.chua.common.support.concurrent.dispatcher.DispatcherProvider 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | chronicle | com.chua.chronicle.support.collector.ChronicleActiveCollector | utils-support-chronicle-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.kv.KvEngine | - | -（消费） | utils-support-chronicle-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-middleware-parent/utils-support-chronicle-starter/src/main/java/com/chua/chronicle/support/kv/ChronicleMapKv.java |
| KvOperations | - | -（消费） | utils-support-chronicle-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-middleware-parent/utils-support-chronicle-starter/src/main/java/com/chua/chronicle/support/kv/ChronicleMapKv.java |

## 4. 任务：已完成

- ~~ChronicleMapKv 补 KvEngine CAS + TTL 并补索引登记~~（2026-12-15，证据：`ChronicleMapKvTest` 3/3（SPI 取用、TTL 落盘+过期剔除、CAS 守卫、incr 保留 TTL；JDK 25 需 `--add-opens`）；值内嵌 `\u0001<expiresAt>\u0001<value>` 尾段、旧裸值兼容；本模块索引登记 `chronicle=`）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中



## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ChronicleActiveCollector、ChronicleDispatcherProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
