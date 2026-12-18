# utils-support-network-parent

远程连接、HTTP/RPC、浏览器、隧道和协议服务器的实现集合。基础 Server/Client/SPI 契约位于 [common](../utils-support-core-parent/utils-support-common-starter/README.md)。版本 `4.0.0.51`、JDK 25；父 POM 不启动监听服务。

## 模块目录

| 模块 README | 主要能力 |
|---|---|
| [multipart](utils-support-multipart-starter/README.md) | multipart 表单解析（`MultipartParser` 的 `fileupload` 实现） |
| [ssh](utils-support-ssh-starter/README.md) | SSH/SFTP 客户端、Shell 服务端、隧道、远程服务与目录轮询 |
| [winrm](utils-support-winrm-starter/README.md) | WinRM 执行、文件与远程服务 |
| [ftp](utils-support-ftp-starter/README.md) | FTP/FTPS 客户端及轮询 |
| [smb](utils-support-smb-starter/README.md) | SMB 客户端、Rust 服务端及 FileStorage |
| [webdav](utils-support-webdav-starter/README.md) | WebDAV FileStorage 与配置加载 |
| [httpclient](utils-support-httpclient-starter/README.md) | Apache HttpClient5 执行器 |
| [okhttp](utils-support-okhttp-starter/README.md) | OkHttp HTTP/SSE 实现 |
| [retrofit](utils-support-retrofit-starter/README.md) | Retrofit 声明式 HTTP 调用 |
| [rpc-sofa](utils-support-rpc-sofa-starter/README.md) | SOFA RPC |
| [rpc-json](utils-support-rpc-json-starter/README.md) | JSON-RPC 2.0 |
| [rpc-dubbo](utils-support-rpc-dubbo-starter/README.md) | Dubbo 服务/客户端与指标 |
| [rpc-zmq](utils-support-rpc-zmq-starter/README.md) | ZeroMQ RPC/Invoker/分发器 |
| [socketio](utils-support-socketio-starter/README.md) | Socket.IO 服务端、Sync 与 DataSync 通道 |
| [rsocket](utils-support-rsocket-starter/README.md) | RSocket TCP 响应式同步与分发 |
| [kcp](utils-support-kcp-starter/README.md) | KCP 消息、请求响应和同步通道；scatter 的 KCP 节点服务端/帧传输与类型化构建器 |
| [armeria](utils-support-armeria-starter/README.md) | Armeria HTTP Server |
| [quarkus](utils-support-quarkus-starter/README.md) | Vert.x HTTP 与 JAX-RS/CDI 桥接 |
| [ip2region](utils-support-ip2region-starter/README.md) | xdb IP 定位 |
| [geoip2](utils-support-geoip2-starter/README.md) | MaxMind mmdb IP 定位 |
| [qqwry](utils-support-qqwry-starter/README.md) | 纯真 IP 库；未登记到本父 POM |
| [syslog](utils-support-syslog-starter/README.md) | 跨平台系统日志查询与监听；未登记到本父 POM |
| [modbus](utils-support-datalake-sink-modbus-starter/README.md) | TCP/UDP/RTU/ASCII 主站、从站；数据湖主动/被动采集 |
| [dht](utils-support-dht-starter/README.md) | Kademlia、KRPC、资源发现及 BEP9 元数据 |
| [dns](utils-support-dns-starter/README.md) | dnsjava 权威 DNS 服务端（`Server` + `DnsServerProvider`，UDP/TCP/EDNS）与解析客户端 |
| [playwright](utils-support-playwright-starter/README.md) | 浏览器引擎、抓取/截图、网页对话与业务压测 |
| [jvppeteer](utils-support-jvppeteer-starter/README.md) | Jvppeteer 浏览器、截图、抓取和网页对话 |
| [cdp](utils-support-cdp-starter/README.md) | JDK CDP 引擎的抓取/解析适配 |
| [ngrok](utils-support-ngrok-starter/README.md) | ngrok Agent SDK 隧道 |
| [cloudflared](utils-support-cloudflared-starter/README.md) | cloudflared 子进程与 Quick/命名隧道 |
| [tailscale](utils-support-tailscale-starter/README.md) | Tailscale Funnel 进程管理 |
| [git](utils-support-git-starter/README.md) | JGit 链式客户端、监听和部署编排 |
| [acme](utils-support-acme-starter/README.md) | ACME 账户、挑战、签发/续签/吊销 |
| [tshark](utils-support-tshark-starter/README.md) | 实时/离线抓包、流重组和会话聚合 |
| [webview](utils-support-webview-starter/README.md) | 系统内核桌面 WebView |
| [webview-jcef](utils-support-webview-jcef-starter/README.md) | JCEF Chromium 与 JS/Java IPC |

> S7 / BACnet / OPC UA / DNP3 / RFID 属数据湖主动采集器，已迁至 `utils-support-datalake-parent`（`utils-support-datalake-sink-*-starter`）。

## 安装与运行条件

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-ssh-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

按实际需求选择客户端或服务端 SPI，端口/认证/超时显式配置，资源用完关闭。浏览器模块需要可运行的浏览器，隧道/抓包模块需要相应程序和系统权限；这些要求见各 README，依赖安装不等于外部运行环境就绪。

playwright 只在本目录有一份实现（`com.chua.playwright.support.{browser,spider,screenshot,doubao,qwen,vidu,benchmark}`），是根 reactor 登记的唯一 `utils-support-playwright-starter` 坐标。

仓库根构建：`mvn -pl utils-support-network-parent -am compile -DskipTests`。返回 [完整目录](../README.md)。
