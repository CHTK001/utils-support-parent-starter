模块：utils-support-asm-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent/utils-support-asm-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：ASM 和 Javassist 代理实现模块（utils-support-asm-starter，utils-support-parent-starter/utils-support-extra-parent/utils-support-asm-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、6 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.bean.BeanCopier、com.chua.common.support.lang.compile.Compiler、com.chua.common.support.lang.script.marker.ScriptMarker、com.chua.common.support.proxy.ProxyFactory；消费 SPI：com.chua.common.support.lang.compile.Compiler
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.bean.BeanCopier（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.bean.BeanCopier 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.compile.Compiler（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.compile.Compiler 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.script.marker.ScriptMarker（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.script.marker.ScriptMarker 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.proxy.ProxyFactory（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.proxy.ProxyFactory 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.bean.BeanCopier | asm | com.chua.asm.support.bean.AsmBeanCopier | utils-support-asm-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.bean.BeanCopier 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.compile.Compiler | asm | com.chua.asm.support.compile.AsmCompiler | utils-support-asm-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.compile.Compiler 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.script.marker.ScriptMarker | dynamic | com.chua.asm.support.script.DynamicScriptMarker | utils-support-asm-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.script.marker.ScriptMarker 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.script.marker.ScriptMarker | asm | com.chua.asm.support.script.DynamicScriptMarker | utils-support-asm-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.script.marker.ScriptMarker 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.ProxyFactory | asm | com.chua.asm.support.proxy.asm.AsmProxyFactory | utils-support-asm-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.ProxyFactory 索引登记；本模块源码含实现类 |
| com.chua.common.support.proxy.ProxyFactory | javassist | com.chua.asm.support.proxy.javassist.JavassistProxyFactory | utils-support-asm-starter | 支持 | META-INF/extensions/com.chua.common.support.proxy.ProxyFactory 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.compile.Compiler | - | -（消费） | utils-support-asm-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-extra-parent/utils-support-asm-starter/src/main/java/com/chua/asm/support/script/DynamicScriptMarker.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查修复 ScriptBeanBuilder/DynamicScriptMarker/OsgiServiceProxyFactory 裸实例化与裸代理~~（2026-12-14，证据：b764d47bf 已入仓，`ReflectUtils.newInstance/newProxy` 门户替换 4 处，保留 fallback 与异常语义；待模块编译输出回填）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：AsmBeanCopier、AsmCompiler、AsmProxyFactory、DynamicScriptMarker、JavassistProxyFactory
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
