模块：utils-support-datalake-sink-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

- 一句话定位：utils-support-datalake-sink-starter 模块（utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter，pom 构建）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、20 条实现登记（ActiveCollector/DataSink/StageProcessor/RowParser）
- 协作契约：提供 SPI：com.chua.datalake.support.spi.collection.ActiveCollector、com.chua.datalake.support.spi.collection.RowParser、com.chua.datalake.support.spi.sink.DataSink、com.chua.datalake.support.spi.stage.StageProcessor；消费 SPI：com.chua.datalake.support.spi.realtime.RealTimeChannel、com.chua.datalake.support.spi.stage.StageProcessor
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.datalake.support.spi.collection.ActiveCollector（8 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.sink.DataSink（4 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.stage.StageProcessor（11 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引（实现明细见 §3；含 4 个 `*-ai` 段） |
| SPI 实现组 com.chua.datalake.support.spi.collection.RowParser（4 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.RowParser 索引（实现明细见 §3） |
| 行解析收口（TCP 按行 / UDP 整包 / HTTP 整包统一过 RowParser） | 支持 | `AbstractPollingCollector` 统一注入；`DefaultCollectorsPortalTest` 缺省行为不变 + `ScriptParserPortalTest` 脚本两式真跑 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.datalake.support.spi.collection.ActiveCollector | engine | com.chua.datalake.support.collector.EngineActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | http-active | com.chua.datalake.support.collector.HttpActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | script | com.chua.datalake.support.collector.ScriptActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | glue | com.chua.datalake.support.collector.ScriptActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | tcp | com.chua.datalake.support.collector.TcpActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | udp | com.chua.datalake.support.collector.UdpActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | kcp | com.chua.datalake.support.collector.KcpActiveCollector | utils-support-datalake-sink-starter | 支持 | 索引登记 + `@Spi("kcp")`；桥 `KcpClient` 一问一答长连接复用，`DefaultCollectorsPortalTest#kcpCollectorDeliversRows` 回环通过 |
| com.chua.datalake.support.spi.collection.ActiveCollector | eip | com.chua.datalake.support.collector.EipActiveCollector | utils-support-datalake-sink-starter | 支持 | 索引登记 + `@Spi("eip")`；注册会话 + SendRRData CIP 最小集，`#eipCollectorDeliversEncapsulationRow` 回环通过 |
| com.chua.datalake.support.spi.sink.DataSink | jdbc | com.chua.datalake.support.sink.JdbcSink | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.sink.DataSink | log | com.chua.datalake.support.sink.LogSink | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.sink.DataSink | realtime | com.chua.datalake.support.sink.RealTimeSink | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.sink.DataSink | statistic | com.chua.datalake.support.sink.StatisticSink | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | cleaner-drop-empty | com.chua.datalake.support.stage.cleaner.DropEmptyCleaner | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | cleaner-trim | com.chua.datalake.support.stage.cleaner.TrimCleaner | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | filter-field | com.chua.datalake.support.stage.filter.FieldFilter | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | filter-null | com.chua.datalake.support.stage.filter.NullFilter | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | parser-json | com.chua.datalake.support.stage.parser.JsonParser | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | standardizer-lowercase-keys | com.chua.datalake.support.stage.standardizer.LowercaseKeysStandardizer | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | standardizer-rename | com.chua.datalake.support.stage.standardizer.RenameStandardizer | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.stage.StageProcessor | filter-ai | com.chua.datalake.support.stage.ai.AiFilter | utils-support-datalake-sink-starter | 支持 | 索引登记；需宿主绑定 `ChatClient`（`AiStageClients`），未绑定 `available()=false` 且 fail-closed |
| com.chua.datalake.support.spi.stage.StageProcessor | parser-ai | com.chua.datalake.support.stage.ai.AiParser | utils-support-datalake-sink-starter | 支持 | 同上；模型须返回 JSON 对象 |
| com.chua.datalake.support.spi.stage.StageProcessor | cleaner-ai | com.chua.datalake.support.stage.ai.AiCleaner | utils-support-datalake-sink-starter | 支持 | 同上 |
| com.chua.datalake.support.spi.stage.StageProcessor | standardizer-ai | com.chua.datalake.support.stage.ai.AiStandardizer | utils-support-datalake-sink-starter | 支持 | 同上 |
| com.chua.datalake.support.spi.collection.RowParser | json | com.chua.datalake.support.collector.parser.JsonRowParser | utils-support-datalake-sink-starter | 支持 | 索引登记 + `@Spi("json")`；现行展开口径（像 JSON 才展开、否则包 value） |
| com.chua.datalake.support.spi.collection.RowParser | text | com.chua.datalake.support.collector.parser.TextRowParser | utils-support-datalake-sink-starter | 支持 | 索引登记 + `@Spi("text")`；门户测试配 text 后 JSON 行保留原文断言 |
| com.chua.datalake.support.spi.collection.RowParser | script | com.chua.datalake.support.collector.parser.ScriptRowParser | utils-support-datalake-sink-starter | 支持 | 索引登记 + `@Spi("script")`；`ScriptFlow` 纯脚本 + `ScriptMarker` bean 两式门户测试断言（引擎未装配时跳过标未实测） |
| com.chua.datalake.support.spi.collection.RowParser | eip | com.chua.datalake.support.collector.parser.EipRowParser | utils-support-datalake-sink-starter | 支持 | 索引登记 + `@Spi("eip")`；解 24 字节封装头并透出 CIP 服务码，畸形帧抛可读异常计失败 |
| com.chua.datalake.support.spi.realtime.RealTimeChannel | - | -（消费） | utils-support-datalake-sink-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/java/com/chua/datalake/support/sink/RealTimeSink.java |
| com.chua.datalake.support.spi.stage.StageProcessor | - | -（消费） | utils-support-datalake-sink-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/java/com/chua/datalake/support/engine/DefaultPipelineEngine.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~行解析收口：新增 RowParser SPI（json/text/script）与基类统一注入，TCP/UDP/HTTP 三家改只搬运~~（2026-12-14，证据：`DefaultCollectorsPortalTest` 缺省行为不变 + `ScriptParserPortalTest` 纯脚本/bean 两式真跑，`Tests run: 15` 合跑全过）
- ~~解析脚本模式：ScriptProvider 纯脚本 + ScriptMarker bean 两模式、三键配置与 SPI 集成~~（2026-12-14，证据：`ScriptParserPortalTest` 2 项真跑（groovy 引擎测试期装配）；脚本入参展开键口径与闭包 call 入口已钉）

- ~~KCP 与 EIP 主动采集器及自带解析器~~（2026-12-15，证据：`KcpActiveCollector`/`EipActiveCollector`/`EipRowParser` 落地；`DefaultCollectorsPortalTest` 9 run/0 fail/1 skipped（含 KCP/EIP 回环）；18196 SPI 目录已列 KCP/EIP；前端服务配置补结构化字段且定向 vue-tsc 本文件 0 新增错误）
- ~~四段 AI 处理实现（`filter-ai`/`parser-ai`/`cleaner-ai`/`standardizer-ai`，消费 `ChatClient`）~~（2026-12-18，证据：`stage/ai/*` 6 个类 + 索引 4 行；`StageProcessorTest` 10/10（4 个 AI 用例：可发现/可用性自报、YES·NO 判定、JSON 合并与替换、缺客户端与坏答案 fail-closed）；`DefaultPipelineEnginePortalTest` 7/7 无回归；`mvn -o install` EXIT=0，spring 侧 `DatalakeManageAutoConfiguration` 绑定器编译 EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：EngineActiveCollector、HttpActiveCollector、ScriptActiveCollector、TcpActiveCollector、UdpActiveCollector、KcpActiveCollector、EipActiveCollector、RowParser（Json/Text/Script/Eip 四实现）、AbstractPollingCollector（统一解析注入）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块。解析归解析层（RowParser），采集器只搬运：TCP 按行 `parseLines`、UDP/HTTP 整包 `parseWhole`；配置键 `parser` 缺省现行行为、`parserScript/parserEngine/parserMode` 三键走脚本、配了 `parserScript` 优先于具名解析器。脚本执行归 ScriptProvider（ScriptFlow）、源码造对象归 ScriptMarker，bean 认 Supplier/Callable/collect|fetch|poll|rows|parse 与闭包 call。
- 易踩坑：Groovy 脚本入参是展开的绑定变量（Map 键逐个暴露为变量）加 `context` 整表，脚本里裸写 `input.xxx` 必报 No such property，须用展开键或 `context.xxx`；内联闭包源码不能被当文件路径读（源码读取须容忍非法路径字符）；引擎是可选装配，未装配时脚本测试按守门跳过标未实测，不得把 skipped 当通过。**AI 段（`*-ai`）不注入 Spring Bean**：客户端只能经 `AiStageClients.bind(...)` 静态绑定（Spring 宿主由 `spring-support-datalake-starter` 的 `AiStageChatClientBinder` 按「`ChatClient` Bean → `ChatClientCatalog#getDefault()`」绑定；按 SPI 名取不到——实现构造器都要 `ChatClientSetting`），未绑定或调用失败一律 fail-closed 丢弃并留痕；`StageProcessor#available()` 默认 true，AI 段覆写为「已绑定才 true」，供 `/v2/datalake/stages` 如实展示。四段共用 `AbstractAiStageProcessor`（`filter-ai` 判 YES/NO，其余三段要求 JSON 对象、按 `merge` 并入），不要在业务侧另写一套 prompt/解析。
- 最近一次大任务结论：2026-12-18 四段 AI 处理落地（`filter-ai`/`parser-ai`/`cleaner-ai`/`standardizer-ai`，6 个新类 + 索引 4 行，`StageProcessorTest` 10/10、引擎门户 7/7）；此前 2026-12-15 KCP/EIP 主动采集器与自带解析器落地（`KcpActiveCollector`/`EipActiveCollector`/`EipRowParser`，`DefaultCollectorsPortalTest` 回环通过，18196 SPI 目录已列 KCP/EIP）；行解析收口三家 + 脚本两模式（2026-12-14，合跑 15 项全过）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
