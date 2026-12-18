模块：utils-support-tshark-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-tshark-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：TShark 网络数据包捕获与解析模块（utils-support-tshark-starter，utils-support-parent-starter/utils-support-network-parent/utils-support-tshark-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 2 个接口、36 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.lang.directory.PolledDirectory、com.chua.common.support.network.protocol.ProtocolRestorer；消费 SPI：com.chua.common.support.network.protocol.ProtocolRestorer
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.lang.directory.PolledDirectory（2 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.protocol.ProtocolRestorer（34 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.directory.PolledDirectory | tshark-capture | com.chua.network.support.tshark.capture.TsharkCapturePolledDirectory | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.directory.PolledDirectory | tshark | com.chua.network.support.tshark.TsharkPolledDirectory | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | amqp | com.chua.network.support.tshark.restorer.AmqpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | arp | com.chua.network.support.tshark.restorer.ArpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | coap | com.chua.network.support.tshark.restorer.CoapProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | dhcp | com.chua.network.support.tshark.restorer.DhcpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | dns | com.chua.network.support.tshark.restorer.DnsProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | email | com.chua.network.support.tshark.restorer.EmailProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | ftp | com.chua.network.support.tshark.restorer.FtpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | http2 | com.chua.network.support.tshark.restorer.Http2ProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | default | com.chua.network.support.tshark.restorer.HttpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | https | com.chua.network.support.tshark.restorer.HttpsProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | icmp | com.chua.network.support.tshark.restorer.IcmpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | im | com.chua.network.support.tshark.restorer.ImAppProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | kafka | com.chua.network.support.tshark.restorer.KafkaProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | mdns | com.chua.network.support.tshark.restorer.MdnsProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | modbus | com.chua.network.support.tshark.restorer.ModbusProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | mongodb | com.chua.network.support.tshark.restorer.MongoDbProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | mqtt | com.chua.network.support.tshark.restorer.MqttProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | msrp | com.chua.network.support.tshark.restorer.MsrpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | mysql | com.chua.network.support.tshark.restorer.MysqlProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | ntp | com.chua.network.support.tshark.restorer.NtpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | postgresql | com.chua.network.support.tshark.restorer.PostgreSqlProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | qq | com.chua.network.support.tshark.restorer.QqProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | rdp | com.chua.network.support.tshark.restorer.RdpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | redis | com.chua.network.support.tshark.restorer.RedisProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | rtp | com.chua.network.support.tshark.restorer.RtpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | rtsp | com.chua.network.support.tshark.restorer.RtspProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | sip | com.chua.network.support.tshark.restorer.SipProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | smb | com.chua.network.support.tshark.restorer.SmbProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | smpp | com.chua.network.support.tshark.restorer.SmppProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | smtp | com.chua.network.support.tshark.restorer.SmtpProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | ssh | com.chua.network.support.tshark.restorer.SshProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | telnet | com.chua.network.support.tshark.restorer.TelnetProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | websocket | com.chua.network.support.tshark.restorer.WebSocketProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | wechat | com.chua.network.support.tshark.restorer.WeChatProtocolRestorer | utils-support-tshark-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.ProtocolRestorer 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.ProtocolRestorer | - | -（消费） | utils-support-tshark-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-network-parent/utils-support-tshark-starter/src/main/java/com/chua/network/support/tshark/PacketParserService.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~补齐丢失的 `TsharkPortableArchive` 源码~~（2026-12-17，证据：`utils-support-tshark-starter` 编译通过、utils 全仓 `clean install` 262 模块 BUILD SUCCESS。按本地仓旧 jar 用 CFR 反编译回填并整理：ZIP/TAR/TAR.GZ/TAR.XZ/DEB 识别、成员绝对路径与链接拒绝、`findExecutable` / `copyToInstall`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：DnsProtocolRestorer、Http2ProtocolRestorer、HttpProtocolRestorer、HttpsProtocolRestorer、TsharkCapturePolledDirectory、TsharkPolledDirectory
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
