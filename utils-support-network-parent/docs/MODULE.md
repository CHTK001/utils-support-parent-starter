模块：utils-support-network-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：网络协议集成父模块：SSH、SFTP、FTP 等（utils-support-network-parent，utils-support-parent-starter/utils-support-network-parent）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 utils-support-ssh-starter | 支持 | 构建清单 modules/workspaces：utils-support-ssh-starter |
| 聚合子模块 utils-support-winrm-starter | 支持 | 构建清单 modules/workspaces：utils-support-winrm-starter |
| 聚合子模块 utils-support-ftp-starter | 支持 | 构建清单 modules/workspaces：utils-support-ftp-starter |
| 聚合子模块 utils-support-symmetric-starter | 支持 | 构建清单 modules/workspaces：utils-support-symmetric-starter |
| 聚合子模块 utils-support-httpclient-starter | 支持 | 构建清单 modules/workspaces：utils-support-httpclient-starter |
| 聚合子模块 utils-support-okhttp-starter | 支持 | 构建清单 modules/workspaces：utils-support-okhttp-starter |
| 聚合子模块 utils-support-retrofit-starter | 支持 | 构建清单 modules/workspaces：utils-support-retrofit-starter |
| 聚合子模块 utils-support-dht-starter | 支持 | 构建清单 modules/workspaces：utils-support-dht-starter |
| 聚合子模块 utils-support-duckduckgo-starter | 支持 | 构建清单 modules/workspaces：utils-support-duckduckgo-starter |
| 聚合子模块 utils-support-agnes-starter | 支持 | 构建清单 modules/workspaces：utils-support-agnes-starter |
| 聚合子模块 utils-support-webdav-starter | 支持 | 构建清单 modules/workspaces：utils-support-webdav-starter |
| 聚合子模块 utils-support-rpc-sofa-starter | 支持 | 构建清单 modules/workspaces：utils-support-rpc-sofa-starter |
| 聚合子模块 utils-support-rpc-json-starter | 支持 | 构建清单 modules/workspaces：utils-support-rpc-json-starter |
| 聚合子模块 utils-support-rpc-dubbo-starter | 支持 | 构建清单 modules/workspaces：utils-support-rpc-dubbo-starter |
| 聚合子模块 utils-support-rpc-zmq-starter | 支持 | 构建清单 modules/workspaces：utils-support-rpc-zmq-starter |
| 聚合子模块 utils-support-kitesurf-starter | 支持 | 构建清单 modules/workspaces：utils-support-kitesurf-starter |
| 聚合子模块 utils-support-playwright-starter | 支持 | 构建清单 modules/workspaces：utils-support-playwright-starter |
| 聚合子模块 utils-support-playwright-osgi-bundle | 支持 | 构建清单 modules/workspaces：utils-support-playwright-osgi-bundle |
| 聚合子模块 utils-support-jvppeteer-starter | 支持 | 构建清单 modules/workspaces：utils-support-jvppeteer-starter |
| 聚合子模块 utils-support-cdp-starter | 支持 | 构建清单 modules/workspaces：utils-support-cdp-starter |
| 聚合子模块 utils-support-kimi-starter | 支持 | 构建清单 modules/workspaces：utils-support-kimi-starter |
| 聚合子模块 utils-support-armeria-starter | 支持 | 构建清单 modules/workspaces：utils-support-armeria-starter |
| 聚合子模块 utils-support-sinch-starter | 支持 | 构建清单 modules/workspaces：utils-support-sinch-starter |
| 聚合子模块 utils-support-jrebel-starter | 支持 | 构建清单 modules/workspaces：utils-support-jrebel-starter |
| 聚合子模块 utils-support-socketio-starter | 支持 | 构建清单 modules/workspaces：utils-support-socketio-starter |
| 聚合子模块 utils-support-rsocket-starter | 支持 | 构建清单 modules/workspaces：utils-support-rsocket-starter |
| 聚合子模块 utils-support-acme-starter | 支持 | 构建清单 modules/workspaces：utils-support-acme-starter |
| 聚合子模块 utils-support-tshark-starter | 支持 | 构建清单 modules/workspaces：utils-support-tshark-starter |
| 聚合子模块 utils-support-smb-starter | 支持 | 构建清单 modules/workspaces：utils-support-smb-starter |
| 聚合子模块 utils-support-ngrok-starter | 支持 | 构建清单 modules/workspaces：utils-support-ngrok-starter |
| 聚合子模块 utils-support-cloudflared-starter | 支持 | 构建清单 modules/workspaces：utils-support-cloudflared-starter |
| 聚合子模块 utils-support-tailscale-starter | 支持 | 构建清单 modules/workspaces：utils-support-tailscale-starter |
| 聚合子模块 utils-support-git-starter | 支持 | 构建清单 modules/workspaces：utils-support-git-starter |
| 聚合子模块 utils-support-kcp-starter | 支持 | 构建清单 modules/workspaces：utils-support-kcp-starter |
| 聚合子模块 utils-support-dns-starter | 支持 | 构建清单 modules/workspaces：utils-support-dns-starter；dnsjava 类库与三门户 SPI 索引 |
| 聚合子模块 utils-support-webview-starter | 支持 | 构建清单 modules/workspaces：utils-support-webview-starter |
| 聚合子模块 utils-support-webview-jcef-starter | 支持 | 构建清单 modules/workspaces：utils-support-webview-jcef-starter |
| 聚合子模块 utils-support-modbus-starter | 支持 | 构建清单 modules/workspaces：utils-support-modbus-starter |
| 聚合子模块 utils-support-s7-starter | 支持 | 构建清单 modules/workspaces：utils-support-s7-starter |
| 聚合子模块 utils-support-bacnet-starter | 支持 | 构建清单 modules/workspaces：utils-support-bacnet-starter |
| 聚合子模块 utils-support-opcua-starter | 支持 | 构建清单 modules/workspaces：utils-support-opcua-starter |
| 聚合子模块 utils-support-dnp3-starter | 支持 | 构建清单 modules/workspaces：utils-support-dnp3-starter |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-network-parent | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~新增 `utils-support-dns-starter`（dnsjava）：`DnsServer` 实现 `Server`（SPI `dns`）与 `DnsServerProvider`（`dnsjava`，UDP/TCP + EDNS），`DnsClient` 实现 `DnsResolverProvider`（`dnsjava`）；scatter 改为纯门户取用并支持按名创建内嵌服务端/云记录管理器~~（2026-12-17，证据：`mvn -o -pl common,dns compile` BUILD SUCCESS；`DnsPortalTest` 2/2；根 README/父 README/父 MODULE 同步）

- ~~迁出能力错位模块（duckduckgo / kimi / sinch / symmetric）~~（2026-12-17，证据：前三个迁入 cloud、symmetric 迁入 datasource；sinch SDK 版本托管上提根 POM；空壳 `utils-support-register-starter` 已删除；`mvn -o -q validate` EXIT=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：未识别到显式入口类（见 §2 扫描范围）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 0 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
