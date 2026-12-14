模块：utils-support-datalake-sink-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：utils-support-datalake-sink-starter 模块（utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter，pom 构建）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 3 个接口、17 条实现登记
- 协作契约：提供 SPI：com.chua.datalake.support.spi.collection.ActiveCollector、com.chua.datalake.support.spi.sink.DataSink、com.chua.datalake.support.spi.stage.StageProcessor；消费 SPI：com.chua.datalake.support.spi.realtime.RealTimeChannel、com.chua.datalake.support.spi.stage.StageProcessor
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.datalake.support.spi.collection.ActiveCollector（6 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.sink.DataSink（4 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.sink.DataSink 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.stage.StageProcessor（7 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.stage.StageProcessor 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.datalake.support.spi.collection.ActiveCollector | engine | com.chua.datalake.support.collector.EngineActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | http-active | com.chua.datalake.support.collector.HttpActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | script | com.chua.datalake.support.collector.ScriptActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | glue | com.chua.datalake.support.collector.ScriptActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | tcp | com.chua.datalake.support.collector.TcpActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | udp | com.chua.datalake.support.collector.UdpActiveCollector | utils-support-datalake-sink-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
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
| com.chua.datalake.support.spi.realtime.RealTimeChannel | - | -（消费） | utils-support-datalake-sink-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/java/com/chua/datalake/support/sink/RealTimeSink.java |
| com.chua.datalake.support.spi.stage.StageProcessor | - | -（消费） | utils-support-datalake-sink-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-starter/src/main/java/com/chua/datalake/support/engine/DefaultPipelineEngine.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：EngineActiveCollector、HttpActiveCollector、ScriptActiveCollector、TcpActiveCollector、UdpActiveCollector
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
