模块：utils-support-crawler-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：抓取/解析 SPI 与数据模型（可插拔 Fetcher / Parser）。爬虫平台已下线，能力由 spring-support-collect-starter 承接；本模块仍被 collect 与 playwright-starter 依赖，不可删除。（utils-support-crawler-starter，utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：com.chua.crawler.support.SpiderFetcher、com.chua.crawler.support.SpiderParser、SpiderAiParser、SpiderFetcher、SpiderLinkExtractor、SpiderParser、SpiderPipeline
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.crawler.support | 支持 | 源码包 com.chua.crawler.support（10 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.crawler.support.model | 支持 | 源码包 com.chua.crawler.support.model（6 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.crawler.support.annotation | 支持 | 源码包 com.chua.crawler.support.annotation（2 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.crawler.support.SpiderFetcher | - | -（消费） | utils-support-crawler-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/fetcher/AutoFetcher.java |
| com.chua.crawler.support.SpiderParser | - | -（消费） | utils-support-crawler-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/parser/AutoParser.java |
| SpiderAiParser | - | -（消费） | utils-support-crawler-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/DefaultSpider.java |
| SpiderFetcher | - | -（消费） | utils-support-crawler-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/DefaultSpider.java |
| SpiderLinkExtractor | - | -（消费） | utils-support-crawler-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/DefaultSpider.java |
| SpiderParser | - | -（消费） | utils-support-crawler-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/DefaultSpider.java、utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/DefaultSpider.java |
| SpiderPipeline | - | -（消费） | utils-support-crawler-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-crawler-starter/src/main/java/com/chua/crawler/support/DefaultSpider.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~补齐丢失的 `BrowserSpiderFetcher` / `BrowserSpiderParser` 源码~~（2026-12-17，证据：`cdp / jvppeteer / playwright` 三个浏览器 starter `mvn clean install` EXIT=0；utils 全仓 `clean install` 262 模块 BUILD SUCCESS。两个基类按契约 + `SpiderParserTest` 重建：静态解析委托 `HtmlParser`，正文为空时经 `BrowserEngine` 渲染 `data:` 文档再提取）
- ~~收窄 crawler 门户测试边界，移除对可选浏览器实现类的静态编译依赖~~（2026-12-24，证据：`SpiderFetcherTest` 只验证 crawler 自有 `HTTP/BROWSER/AUTO` 目录与未知实现；`mvn -o -B -f utils-support-core-parent/utils-support-crawler-starter/pom.xml clean test -Dmaven.test.skip=false -DskipTests=false`：1/1 通过）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.crawler.support、com.chua.crawler.support.annotation、com.chua.crawler.support.model
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：本模块只提供抓取契约和基础 HTTP/BROWSER/AUTO 实现；CDP、Jvppeteer、Playwright 属独立可选 starter，测试和消费方不能直接把这些实现类写进本模块编译路径。
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
