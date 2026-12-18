模块：utils-support-ast-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent/utils-support-ast-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：基于 Java AST (Abstract Syntax Tree) 的编译期注解处理器，利用 javac Tree API 在编译阶段修改和生成代码。

        支持的注解及功能：
        - @DefaultValue    : 为字段或方法参数提供默认值
        - @NonNull         : 自动生成非空 (null) 校验代码
        - @Slf4j           : 自动注入并初始化 Slf4j Logger 对象
        - @ToString        : 自动生成 toString() 方法
        - @Trimmed         : 自动对 String 类型字段调用 String.trim() 去除首尾空格
        - @OptionalCode    : 支持条件代码块或可选代码生成
        - @SneakyThrows    : 优雅地抛出受检异常，无需在方法签名中声明 throws

        核心实现：
        - 基于 javax.annotation.processing.AbstractProcessor 与 javac Tree API
        - 纯编译期处理，无运行时依赖，零性能损耗（utils-support-ast-starter，utils-support-parent-starter/utils-support-extra-parent/utils-support-ast-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.ast.support.processor | 支持 | 源码包 com.chua.ast.support.processor（12 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.ast.support.annotation | 支持 | 源码包 com.chua.ast.support.annotation（10 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.ast.support.trace | 支持 | 源码包 com.chua.ast.support.trace（1 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-ast-starter | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：本模块 6 处改为 `ReflectUtils.loadClass(...)`（`AstUtils` / `AbstractAstProcessor` / `TraceContext`×4），保留 `ClassNotFoundException` 语义；三个类本就依赖 `utils-support-common-starter`，`mvn -o -q install` EXIT=0 后用 `utils-support-tinypinyin-starter` 走 `annotationProcessorPaths` 真实编译 EXIT=0（证明注解处理器路径上 `ReflectUtils` 可达）；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.ast.support.annotation、com.chua.ast.support.processor、com.chua.ast.support.trace
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
