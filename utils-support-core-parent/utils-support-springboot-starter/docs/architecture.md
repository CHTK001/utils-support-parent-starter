# utils-support-springboot-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 15 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Configuration["Configuration · 8"]
  L_AutoConfiguration["AutoConfiguration · 8"]
  L_Configuration -.-> L_AutoConfiguration
```

| 层 | 文件数 |
| --- | --- |
| Configuration | 8 |
| AutoConfiguration | 8 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_springboot_support_autoconfigure["com.chua.springboot.support.autoconfigure · 7"]
  P_com_chua_springboot_support_properties["com.chua.springboot.support.properties · 4"]
  P_com_chua_springboot_support_context["com.chua.springboot.support.context · 3"]
  P_com_chua_springboot_support_application["com.chua.springboot.support.application · 1"]
```

## 3. 入口与使用流程


**自动配置登记**（`META-INF/spring/...AutoConfiguration.imports`）：

- `com.chua.springboot.support.autoconfigure.UtilsSpringBootAutoConfiguration`
- `com.chua.springboot.support.autoconfigure.CollapseAutoConfiguration`
- `com.chua.springboot.support.autoconfigure.LockAutoConfiguration`
- `com.chua.springboot.support.autoconfigure.RateLimiterAutoConfiguration`
- `com.chua.springboot.support.autoconfigure.CircuitBreakerAutoConfiguration`
- `com.chua.springboot.support.autoconfigure.DispatcherAutoConfiguration`
- `com.chua.springboot.support.context.ObjectContextAutoConfiguration`

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
