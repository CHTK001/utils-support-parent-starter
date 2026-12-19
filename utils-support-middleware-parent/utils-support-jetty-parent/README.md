# utils-support-jetty-parent

Jetty 12 容器族聚合模块（父 POM，不产出代码）。版本 `4.0.0.51`、JDK 25。

## 模块目录

| 模块 README | 主要能力 |
|---|---|
| [jetty](utils-support-jetty-starter/README.md) | `WebContainer` / `RuntimeLauncher` 的 Jetty 12（ee10）实现 + WebTransport `Server`/`Client`（随模块交付 Rust `wtransport` 侧车） |

## 为什么单独成父模块

Jetty 12.1 走 `jakarta.servlet` 6 + `org.eclipse.jetty.ee10`，与仓库里已有的 Jetty 11（javax servlet，供 guacamole 使用）**不能同 classpath 混版**。单独成父模块便于：

- 在父 POM 统一托管 `jetty.version`（当前 `12.1.15`），整族同版；
- `utils-support-jetty-starter` 把 WebTransport 的 `Server`/`Client` 一起收进来（`com.chua.jetty.support.webtransport`），QUIC/HTTP3 帧层由模块内 `sidecar/`（Rust `wtransport`）提供——Jetty 12.1 本身只有 HTTP/3，没有 WebTransport 层（见子模块 README §6）。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-jetty-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 边界

- 在本仓库内属于 `utils-support-middleware-parent` 的容器适配分组，与 `utils-support-tomcat-starter`、`utils-support-undertow-starter` 平级。
- 只提供容器/启动器实现，不携带 Spring 装配；宿主要用 Jetty 就自行替换 Servlet 容器依赖（本模块不会顶替宿主已有的 Tomcat）。
- **不要**与 `spring-boot-starter-web`（Tomcat）或 guacamole 的 Jetty 11 同进程混跑；Jetty 12.1 的 `ee10` 与 Jetty 11 的 `javax.servlet` 不兼容。
