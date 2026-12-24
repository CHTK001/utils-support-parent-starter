模块：utils-support-chronicle-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-chronicle-starter｜构建：pom.xml｜最后更新：2026-12-24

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

- ~~ChronicleMapKv 补 KvEngine CAS + TTL 并补索引登记~~（2026-12-15，证据：`ChronicleMapKvTest` 2/2（2026-12-24 删除纯 SPI assertNotNull 用例后保留 TTL 落盘+过期剔除、CAS 守卫、incr 保留 TTL 两个真功能用例；JDK 25 需 `--add-opens`）；值内嵌 `\u0001<expiresAt>\u0001<value>` 尾段、旧裸值兼容；本模块索引登记 `chronicle=`）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中



## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ChronicleActiveCollector、ChronicleDispatcherProvider、ChronicleMapKv（KvEngine SPI `chronicle`）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块。`ChronicleMapKv` 的 TTL 用值内嵌尾段 `\u0001<expiresAtMillis>\u0001<value>`（旧裸值兼容读），CAS 走 `ChronicleMap.compute` 条目级原子
- 易踩坑：**Chronicle 在 JDK 17+ 强封装下初始化必须有 `--add-opens`（`java.base/java.lang`、`java.base/java.lang.reflect`、`java.base/java.util`、`java.base/java.util.concurrent`、`java.base/java.io`）+ `--add-exports java.base/jdk.internal.ref`、`java.base/sun.nio.ch` 等（见 pom 的 surefire argLine）**。缺这些参数时 `net.openhft.chronicle.core.Jvm` 类初始化抛 `ExceptionInInitializerError`，而 SPI 取用会**静默返回 null**（不是抛异常）——表象是「chronicle 引擎没注册」，实际是 JVM 参数缺失；2026-12-15 端到端核对实测：无 add-opens 时 `EXTENSIONS` 列出 CHRONICLE 但 `getExtension("chronicle")` 为 null、4/5 解析；补齐后 5/5 且 cas=true/ttl=true。部署宿主用 chronicle 时必须在启动参数里带同一组 `--add-opens/--add-exports`
- 最近一次大任务结论：2026-12-24 删除仅断言 SPI 解析非空的 `spiResolvesChronicle`，`ChronicleMapKvTest` 2/2 全过；2026-12-15 补 KvEngine CAS+TTL 并登记索引；同日端到端 SPI 目录核对 5/5（含 add-opens 依赖验证）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
