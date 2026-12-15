模块：utils-support-datasearch-sms-jiemahao-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datatask-parent/utils-support-datasearch-sms-jiemahao-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：接码号（jiemahao.com）Playwright 浏览器接码可选实现，供需要真实浏览器会话取码的宿主按需装配。
- 依赖方向：上游依赖 `utils-support-datasearch-starter`（SmsCodeProvider 契约）、`utils-support-playwright-starter`（浏览器自动化）、`utils-support-common-starter`（工具）；OSGi 扩展包自带 Jsoup 运行库。
- 边界：datasearch 核心只保留契约与无 Playwright 实现；本模块是可选实现，未安装时 jiemahao SPI 不注册，不影响核心启动。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.datasearch.sms.spi.SmsCodeProvider`；OSGi profile 产出 `-osgi` classifier bundle。
- 协作契约（与相邻模块）：实现 `SmsCodeProvider` SPI（别名 `jiemahao`），并实现 `PolledDirectory` 目录轮询取码。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 接码取码（Playwright 会话 + 页面解析） | 支持 | `JieMaHaoSmsCodeProvider`/`JieMaHaoPlaywrightFetcher` 本模块源码；`mvn -o compile` 通过（2026-12-14）；真实站点链路未实测 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.datasearch.sms.spi.SmsCodeProvider | jiemahao | com.chua.common.support.datasearch.sms.spi.playwright.JieMaHaoSmsCodeProvider | utils-support-datasearch-sms-jiemahao-starter | 支持 | `@Spi("jiemahao")`（JieMaHaoSmsCodeProvider.java:88）与 `target/osgi/META-INF/extensions/...SmsCodeProvider` 索引 |

## 4. 任务：已完成

- ~~README 建设：Turnstile 流程/轮询事件/系统属性/同包发现/OSGi 打包与限制逐项说明~~（2026-12-15，证据：README.md 与 `JieMaHaoSmsCodeProvider`/`JieMaHaoPlaywrightFetcher`/pom 逐项核对；jar 内含 `.../sms/spi/` 目录项证明同包递归扫描可见；编码 BOM=0/FFFD=0）

- ~~恢复模块 POM 并通过编译~~（2026-12-14，证据：POM 按已构建 jar 内嵌 POM 恢复；`mvn -o compile` BUILD SUCCESS）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实站点取码链路复验（原因：本轮仅恢复 POM 与编译；前置：备真实接码账号后以 Playwright 会话取码断言）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`JieMaHaoSmsCodeProvider`（SPI `jiemahao`）、`JieMaHaoPlaywrightFetcher`
- 当前有效口径：可选实现按需引入，未装即不注册；OSGi 包自带 Jsoup（`lib/jsoup-${jsoup.version}.jar`）
- 易踩坑：Turnstile 短信页须真实浏览器会话，直连 HTTP 取码会被挑战拦截
- 最近一次大任务结论：2026-12-14 恢复 POM 使 datatask-parent 子模块可解析；真实链路未实测
