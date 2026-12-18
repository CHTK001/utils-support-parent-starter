# utils-support-playwright-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 14 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Client["Client · 3"]

```

| 层 | 文件数 |
| --- | --- |
| Client | 3 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_playwright_support_browser["com.chua.playwright.support.browser · 4"]
  P_com_chua_playwright_support_doubao["com.chua.playwright.support.doubao · 2"]
  P_com_chua_playwright_support_qwen["com.chua.playwright.support.qwen · 2"]
  P_com_chua_playwright_support_spider["com.chua.playwright.support.spider · 2"]
  P_com_chua_playwright_support_vidu["com.chua.playwright.support.vidu · 2"]
  P_com_chua_playwright_support_benchmark["com.chua.playwright.support.benchmark · 1"]
  P_com_chua_playwright_support_screenshot["com.chua.playwright.support.screenshot · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.ai.chat.ChatClient` | 3 | utils-support-browser-parent/utils-support-playwright-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.chat.ChatClient |
| extensions | `com.chua.common.support.browser.BrowserEngine` | 2 | utils-support-browser-parent/utils-support-playwright-starter/src/main/resources/META-INF/extensions/com.chua.common.support.browser.BrowserEngine |
| extensions | `com.chua.crawler.support.SpiderFetcher` | 1 | utils-support-browser-parent/utils-support-playwright-starter/src/main/resources/META-INF/extensions/com.chua.crawler.support.SpiderFetcher |
| extensions | `com.chua.crawler.support.SpiderParser` | 1 | utils-support-browser-parent/utils-support-playwright-starter/src/main/resources/META-INF/extensions/com.chua.crawler.support.SpiderParser |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
