模块：utils-support-groovy-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent/utils-support-groovy-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：Groovy 脚本引擎模块，提供动态脚本执行和 DSL 支持功能。
        主要功能：
        - 🔧 脚本执行：动态执行 Groovy 脚本代码
        - 📝 DSL 支持：创建领域特定语言和配置脚本
        - 🔄 热加载：运行时动态加载和执行脚本
        - 📊 变量绑定：Java 对象与 Groovy 脚本的双向绑定
        - 🎯 模板引擎：基于 Groovy 的模板生成功能
        - 🛠️ 工具集成：与 Java 生态系统无缝集成
        - 📈 性能优化：脚本编译缓存和执行优化
        - 🔍 调试支持：脚本调试和错误追踪
        适用场景：
        - 规则引擎开发
        - 配置脚本管理
        - 动态业务逻辑
        - 模板代码生成
        - 自动化测试脚本
        - 系统配置管理（utils-support-groovy-starter，utils-support-parent-starter/utils-support-extra-parent/utils-support-groovy-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、4 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.compile.Compiler、com.chua.common.support.lang.script.marker.ScriptMarker、com.chua.common.support.objects.definition.ScriptDefinition、com.chua.common.support.task.script.ScriptProvider；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.compile.Compiler（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.compile.Compiler 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.script.marker.ScriptMarker（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.script.marker.ScriptMarker 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.objects.definition.ScriptDefinition（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.objects.definition.ScriptDefinition 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.task.script.ScriptProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.task.script.ScriptProvider 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.compile.Compiler | groovy | com.chua.groovy.support.compile.GroovyCompiler | utils-support-groovy-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.compile.Compiler 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.script.marker.ScriptMarker | groovy | com.chua.groovy.support.script.GroovyScriptMarker | utils-support-groovy-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.script.marker.ScriptMarker 索引登记；本模块源码含实现类 |
| com.chua.common.support.objects.definition.ScriptDefinition | groovy | com.chua.groovy.support.script.GroovyScriptDefinition | utils-support-groovy-starter | 支持 | META-INF/extensions/com.chua.common.support.objects.definition.ScriptDefinition 索引登记；本模块源码含实现类 |
| com.chua.common.support.task.script.ScriptProvider | groovy | com.chua.groovy.support.script.GroovyScriptProvider | utils-support-groovy-starter | 支持 | META-INF/extensions/com.chua.common.support.task.script.ScriptProvider 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~父模块归位（filesystem → extra）~~（2026-12-17，证据：目录与 POM `<parent>` 已改；`mvn -o -q validate` EXIT=0、`mvn -o -q compile` EXIT=0；与 asm/ast 同属编译与脚本扩展）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：GroovyCompiler、GroovyScriptDefinition、GroovyScriptMarker、GroovyScriptProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
