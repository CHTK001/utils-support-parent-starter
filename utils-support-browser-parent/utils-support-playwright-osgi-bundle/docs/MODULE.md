模块：utils-support-playwright-osgi-bundle｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-browser-parent/utils-support-playwright-osgi-bundle｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：Playwright 1.63 的 OSGi bundle（内嵌 Playwright API、driver、driver-bundle、Gson 与 jspecify，导出 `com.microsoft.playwright.*` 包），供可选 bundle 在 Felix 中按需安装。
- 依赖方向：构建期经 maven-dependency-plugin 拷贝 playwright/driver/driver-bundle/gson/jspecify 至 `target/osgi/lib`（版本随根 POM 的 `${playwright.version}`）；无编译期业务依赖。
- 边界：只打 bundle 包，不含业务实现；Playwright 引擎实现归 `utils-support-playwright-starter`。
- 装配入口：OSGi 清单（Bundle-SymbolicName=`utils-support-playwright-osgi`，Export-Package=`com.microsoft.playwright*`）。
- 协作契约（与相邻模块）：无 SPI 提供与消费，OSGi 导入方经 Export-Package 取包。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| OSGi bundle 打包（内嵌 lib + Export-Package 清单） | 未实测 | POM 已按已构建 jar 内嵌 POM 恢复；`target/` 已含构建产物，重新打包未在本轮复跑 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 本模块无 SPI 提供与消费 | - | - | utils-support-playwright-osgi-bundle | 未实测 | 无 `META-INF/extensions`、无 `@Spi`（grep 证据：恢复的 POM 无 dependencies、仅 maven-jar-plugin 清单条目） |

## 4. 任务：已完成

- ~~README 建设：打包产物/MANIFEST 关键项/安装顺序与「只带 jar 不带浏览器」边界~~（2026-12-15，证据：README.md 与 pom.xml 逐项核对；`mvn -o package` EXIT=0，解出 MANIFEST 与文档一致；Felix 安装未实测；编码 BOM=0/FFFD=0）

- ~~恢复模块 POM~~（2026-12-14，证据：POM 按已构建 jar 内嵌 POM 恢复，与 jar 内 `META-INF/maven/com.chua/utils-support-playwright-osgi-bundle/pom.xml` 一致）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 重新打包并在 Felix 中安装冒烟（原因：本轮只恢复 POM 恢复解析，未复跑 package；前置：`mvn -o package` 后以 OSGi 安装+导出包可达作判据）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：无 Java 类，manifest 驱动（Bundle-ClassPath 已逐项列明内嵌 lib）
- 当前有效口径：Playwright 版本随根 POM `${playwright.version}` 单源；gson/jspecify 版本为模块内属性
- 易踩坑：无 src 时 Maven 仍可打包（classesDirectory 指 `target/osgi`），需先跑 dependency copy 阶段生成 lib
- 最近一次大任务结论：2026-12-14 恢复 POM 使 reactor 可解析；打包与 Felix 安装未实测
