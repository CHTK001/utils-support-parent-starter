模块：utils-support-webrtc-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-webrtc-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：基于 webrtc-java 的 WebRTC 远控实现：Java 服务端 + 浏览器客户端（utils-support-webrtc-starter，utils-support-parent-starter/utils-support-webrtc-parent/utils-support-webrtc-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.webrtc.model | 支持 | 源码包 com.chua.webrtc.model（13 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.webrtc.server | 支持 | 源码包 com.chua.webrtc.server（4 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.webrtc.control | 支持 | 源码包 com.chua.webrtc.control（2 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| ScreenCaptureService | webrtc.desktop-capture（order=10） | com.chua.webrtc.capture.JavaScreenCaptureService | utils-support-webrtc-starter | 支持（已注册，同包扫描） | `@Spi(value="webrtc.desktop-capture", order=10)`；无索引，靠同包扫描 |
| ControlService | webrtc.input-sender（order=10） | com.chua.webrtc.input.JavaInputSender | utils-support-webrtc-starter | 支持（已注册，同包扫描） | `@Spi(value="webrtc.input-sender", order=10)`；同上 |
| WebRtcService | webrtc | com.chua.webrtc.server.WebRtcServer | utils-support-webrtc-starter | 支持（已注册，同包扫描） | `@Spi("webrtc")`；同上 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：configuration-processor optional→provided、Java-WebSocket 版本上提根 DM~~（2026-12-14，证据：test 作用域版本 1.6.0 已入 utils 根 dependencyManagement；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.webrtc.control、com.chua.webrtc.model、com.chua.webrtc.server
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
