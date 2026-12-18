模块：utils-support-springboot-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-springboot-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Utils Support Spring Boot Starter - Spring Boot 自动配置模块

        基于 utils-support-spring-starter，提供：
        - 自动配置（AutoConfiguration）
        - ApplicationContext 注入
        - 日期转换 / Formatter 自动注册
        - API 统一配置（版本控制、编解码、灰度、CORS、Mock、Feature Flag）
        - SpringBootObjectContext（集成 OSGI 模块上下文）（utils-support-springboot-starter，utils-support-parent-starter/utils-support-core-parent/utils-support-springboot-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：AutoConfiguration.imports 7 条（com.chua.springboot.support.autoconfigure.UtilsSpringBootAutoConfiguration、com.chua.springboot.support.autoconfigure.CollapseAutoConfiguration、com.chua.springboot.support.autoconfigure.LockAutoConfiguration、com.chua.springboot.support.autoconfigure.RateLimiterAutoConfiguration、com.chua.springboot.support.autoconfigure.CircuitBreakerAutoConfiguration 等 7 项）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.springboot.support.autoconfigure | 支持 | 源码包 com.chua.springboot.support.autoconfigure（7 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.springboot.support.properties | 支持 | 源码包 com.chua.springboot.support.properties（4 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.springboot.support.context | 支持 | 源码包 com.chua.springboot.support.context（3 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-springboot-starter | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.springboot.support.autoconfigure、com.chua.springboot.support.context、com.chua.springboot.support.properties
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
