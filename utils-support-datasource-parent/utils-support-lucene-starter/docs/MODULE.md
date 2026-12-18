模块：utils-support-lucene-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datasource-parent/utils-support-lucene-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：Lucene全文搜索ORM（utils-support-lucene-starter，utils-support-parent-starter/utils-support-datasource-parent/utils-support-lucene-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、1 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.datasource.engine.Engine；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.datasource.engine.Engine（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.datasource.engine.Engine | lucene | com.chua.lucene.support.engine.LuceneEngine | utils-support-lucene-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.transfer.SqlTransferConnector | lucene | com.chua.lucene.support.transfer.LuceneTransferConnector | utils-support-lucene-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.transfer.SqlTransferConnector 索引登记；`LuceneTransferConnectorTest` 5/5（查询表达式双向，写语句与表达式/聚合投影显式不支持——Lucene 无文本写语言与投影/聚合概念） |

## 4. 任务：已完成

- ~~SQL ↔ Lucene 查询表达式转换器~~（2026-12-18，证据：`LuceneTransferConnectorTest` 5/5；引擎保留类型感知的 `IntPoint/LongPoint` 构造，转换器提供字符串形态与反向解析）

- ~~Lucene 无提交索引删除/更新缺口 + 查询列名归一~~（2026-12-15，证据：新增 `hasCommittedIndex`——无 `segments*` 的目录在 `search/searchPage/executeNewQuery/searchDocuments` 返回空而非抛 `IndexNotFoundException`；新增 `resolveIndexField`/`toCamelCase` 把 wrapper 生成的下划线列名（`emp_no`）映射回索引驼峰字段名（`empNo`）。修复前删除恒 `del=0`，修复后 `del=1`、剩 4 行、索引侧 `Bezalel` 检索归零；子类探针 `pass=43 fail=0`；模块 `mvn -o compile` EXIT=0；证据 `D:\ch\验收报告\03-数据中心\文件表生产级验收\lucene-delete-output.txt` 与 `LuceneDeleteProbe.java`）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查修复 EntityDocumentConverter 裸构造器实例化~~（2026-12-14，证据：b764d47bf 已入仓，`ReflectUtils.newInstance(ctor, args)` 保留受检异常语义；待模块编译输出回填）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：LuceneEngine
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑：① 索引字段名是 Java 驼峰（`empNo`），wrapper 的 `where` 是下划线列名（`emp_no`），必须经 `resolveIndexField` 归一，否则精确/范围查询查无命中（删/改静默 0 行），而对象查询先走内存缓存看不出问题；② 内存/新建目录无 `segments*` 时 `DirectoryReader.open` 抛 `IndexNotFoundException`，读/删/改都要按「无段=无数据/无命中」处理；③ `insert` 只进内存缓存不建索引，验删除前必须先 `index()`；④ `search(Class,String)` 依赖写入侧把可检索文本拼进 `CONTENT`，否则全文检索恒 0 条。
- 最近一次大任务结论：2026-12-15 修复 Lucene 删除/更新两处真缺陷（无提交索引开目录抛异常 → 返回空；下划线列名 vs 驼峰索引字段 → `resolveIndexField` 归一），删除 `del=1` 且索引侧关键词归零、子类探针 `pass=43 fail=0`，模块 `mvn -o compile` EXIT=0。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
