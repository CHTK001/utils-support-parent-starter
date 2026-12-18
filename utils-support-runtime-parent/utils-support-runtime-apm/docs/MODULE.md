模块：utils-support-runtime-apm｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-runtime-parent/utils-support-runtime-apm｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：运行时 APM：日志/网络/文件/链路追踪字节码插桩，通过 agentmain 注入（utils-support-runtime-apm，utils-support-parent-starter/utils-support-runtime-parent/utils-support-runtime-apm）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、1 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.apm.OtnlEngine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.apm.OtnlEngine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.apm.OtnlEngine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.apm.OtnlEngine | hotspot | com.chua.runtime.apm.engine.HotspotOtnlEngine | utils-support-runtime-apm | 支持 | META-INF/extensions/com.chua.common.support.apm.OtnlEngine 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：本模块 5 处改为 `ReflectUtils.loadClass(...)`（`ApmStorageClassLoader`×3 / `SqliteSession` / `StorageManager`），保留 `ClassNotFoundException` 语义；`mvn -o -q compile -Dmaven.test.skip=true` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查分类 APM 日志拼接命中~~（2026-12-14，证据：`ApmStorageClassLoader`/`StorageManager` 为 `lombok.extern.java.Log` 的 JUL 日志、`SqliteStorage` 注释明示用 `@Log` 而非 `@Slf4j`，字符串拼接属 JUL 口径非 slf4j 占位符误用，保持不改；见全仓 P3C 报告五次增量）
- ~~依赖瘦身：sqlite-jdbc 无作用域→runtime~~（2026-12-15，证据：源码仅隔离加载器以 `Class.forName("org.sqlite.JDBC")` 运行时取驱动（SqliteSession/ApmStorageClassLoader），零 `org.sqlite` 直引；与 utils-support-runtime-agent 打包口径一致；先 install utils-support-runtime-protocol 4.0.0.51 补齐本地仓陈旧产物后 `mvn -o clean compile` BUILD SUCCESS，107 源文件）

- ~~BoundedRecordList 迁出到 utils-common（原 `com.chua.runtime.apm.handler.BoundedRecordList` 删除，改用 `com.chua.common.support.collection.BoundedRecordList`；8 个处理器字段/构造改指共享实现；`TraceHandler` 的 Span 历史改按下限 10000 自动淘汰，`getSpans()` 返回快照）~~（2026-12-17，证据：runtime-apm `mvn -o -q compile` EXIT=0；common 侧 `BoundedRecordListTest` 5/5 与 `mvn -o install '-Dmaven.test.skip=true'` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：HotspotOtnlEngine
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 4 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 有界记录口径（2026-12-17 定版）：本模块「最近 N 条」历史（传输 / 日志 / 网络 / 文件 / Span）统一用 `com.chua.common.support.collection.BoundedRecordList`，不再自写同步列表 + `remove(0)`；`TraceHandler.getSpans()` 已改返回不可变快照（旧实现返回活视图），`begin()` 用 `add` 返回的被淘汰 Span 在索引中摘除，`spanMap` 不会随淘汰泄漏。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
