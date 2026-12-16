# utils-support-playwright-osgi-bundle

Playwright 的 OSGi bundle 打包模块：把 `com.microsoft.playwright:playwright`、`driver`、`driver-bundle` 与它们的运行期依赖（Gson、jspecify）内嵌进一个 Felix 可安装的 bundle，导出 `com.microsoft.playwright.*`。**本模块没有 Java 源码**，只有 POM 与打包配置。

## 为什么需要它

Playwright 的 jar 不是 OSGi bundle（没有 `Bundle-SymbolicName` / `Export-Package`），Felix 里无法直接安装。可选 bundle（如 `utils-support-datasearch-sms-jiemahao-starter` 的 `-Posgi` 产物）需要 `com.microsoft.playwright.*` 时，由本模块提供可解析的提供者，避免让每个可选包各自内嵌一份 Playwright。

## 构建产物

执行 `package` 后得到 `utils-support-playwright-osgi-bundle-4.0.0.51.jar`，其 MANIFEST 关键项：

| 项 | 值 |
| --- | --- |
| `Bundle-SymbolicName` | `utils-support-playwright-osgi` |
| `Bundle-Version` | `${project.version}`（当前 `4.0.0.51`） |
| `Bundle-ClassPath` | `.` + `lib/playwright-1.63.0.jar`、`lib/driver-1.63.0.jar`、`lib/driver-bundle-1.63.0.jar`、`lib/gson-2.15.0.jar`、`lib/jspecify-1.0.1.jar` |
| `Export-Package` | `com.microsoft.playwright`、`.assertions`、`.impl`、`.impl.driver`、`.impl.driver.jar`、`.impl.junit`、`.junit`、`.options` |
| `DynamicImport-Package` | `*` |

- Playwright 版本取根 POM 的 `playwright.version`（当前 `1.63.0`）；Gson / jspecify 的版本是本模块私有属性，只服务于 bundle 内嵌。
- 内嵌 jar 在 `prepare-package` 阶段由 `maven-dependency-plugin` 拷到 `target/osgi/lib`，再整体作为 jar 内容打包；`classesDirectory` 指向 `target/osgi`，源码目录为空。

## 使用

1. 在 Felix / OSGi 宿主里安装并启动本 bundle：

```bash
# 以 OSGi SSH shell 为例
bundle:install file:/path/utils-support-playwright-osgi-bundle-4.0.0.51.jar
bundle:start <id>
```

2. 再安装依赖它的可选 bundle（如 jiemahao 的 `-Posgi` 产物）。可选 bundle 用 `DynamicImport-Package: *` 在运行期解析到本 bundle 导出的 Playwright 包。

3. Playwright 运行时还需要浏览器二进制（`ms-playwright` 缓存或 `PLAYWRIGHT_BROWSERS_PATH` 指定的目录）。**本 bundle 只带 Java 侧 jar，不带 Chromium**；无浏览器时 API 可加载但 `launch()` 会失败。

## 版本与依赖

- Playwright 三个制品与内嵌 Gson / jspecify 的版本都写在本模块 POM（Playwright 引自根 POM 属性）；不通过 `dependencyManagement` 引入依赖，`<dependencies>` 为空。
- 内嵌的 jar 是**未裁剪的原制品**，bundle 体积随 Playwright 版本增长（driver-bundle 内含各平台驱动）。

## 验证边界

- 构建：`mvn -o -pl utils-support-network-parent/utils-support-playwright-osgi-bundle -DskipTests package` 生成上述 jar 与 MANIFEST（2026-12-15 实测 EXIT=0，MANIFEST 的 `Bundle-ClassPath` / `Export-Package` / `DynamicImport-Package` 与上表一致）。
- **真实 Felix 安装 + 可选 bundle 解析未实测**：本模块只负责打包，安装/启动需在 OSGi 宿主里验证；未验证前不要把「bundle 已生成」当成「OSGi 链路已通」。
- 无自动化测试；模块内也没有可运行的业务代码。

## 构建

```bash
mvn -o -pl utils-support-network-parent/utils-support-playwright-osgi-bundle -DskipTests package
```

返回 [网络、浏览器与协议分组](../README.md)。
