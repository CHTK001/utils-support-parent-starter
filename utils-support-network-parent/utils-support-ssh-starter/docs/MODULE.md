模块：utils-support-ssh-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-ssh-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：SSH/SFTP 协议集成，基于 Apache MINA SSHD（utils-support-ssh-starter，utils-support-parent-starter/utils-support-network-parent/utils-support-ssh-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 6 个接口、9 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.config.loader.ConfigSaveOrLoader、com.chua.common.support.lang.directory.PolledDirectory、com.chua.common.support.network.protocol.client.FileClient、com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser、com.chua.common.support.task.backup.BackupUploader、com.chua.ssh.support.client.SshAuthProvider；消费 SPI：com.chua.common.support.lang.view.ViewParser、com.chua.common.support.service.RemoteServiceManager、SshAuthProvider
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.config.loader.ConfigSaveOrLoader（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.config.loader.ConfigSaveOrLoader 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.lang.directory.PolledDirectory（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.protocol.client.FileClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.client.FileClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.task.backup.BackupUploader（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.task.backup.BackupUploader 索引（实现明细见 §3） |
| SPI 实现组 com.chua.ssh.support.client.SshAuthProvider（4 个实现） | 支持 | META-INF/extensions/com.chua.ssh.support.client.SshAuthProvider 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.config.loader.ConfigSaveOrLoader | sftp | com.chua.ssh.support.config.SftpConfigSaveOrLoader | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.common.support.config.loader.ConfigSaveOrLoader 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.directory.PolledDirectory | - | com.chua.ssh.support.directory.SftpPolledDirectory | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.protocol.client.FileClient | - | com.chua.ssh.support.client.SftpFileClientSpi | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.common.support.network.protocol.client.FileClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser | shell-method | com.chua.ssh.support.parser.ShellMethodServerHandlerParser | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser 索引登记；本模块源码含实现类 |
| com.chua.common.support.task.backup.BackupUploader | - | com.chua.ssh.support.backup.SftpBackupUploader | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.common.support.task.backup.BackupUploader 索引登记；本模块源码含实现类 |
| com.chua.ssh.support.client.SshAuthProvider | none | com.chua.ssh.support.client.NoneAuthProvider | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.ssh.support.client.SshAuthProvider 索引登记；本模块源码含实现类 |
| com.chua.ssh.support.client.SshAuthProvider | password | com.chua.ssh.support.client.PasswordAuthProvider | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.ssh.support.client.SshAuthProvider 索引登记；本模块源码含实现类 |
| com.chua.ssh.support.client.SshAuthProvider | public-key | com.chua.ssh.support.client.PublicKeyAuthProvider | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.ssh.support.client.SshAuthProvider 索引登记；本模块源码含实现类 |
| com.chua.ssh.support.client.SshAuthProvider | ssh-agent | com.chua.ssh.support.client.SshAgentAuthProvider | utils-support-ssh-starter | 支持 | META-INF/extensions/com.chua.ssh.support.client.SshAuthProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.view.ViewParser | - | -（消费） | utils-support-ssh-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-network-parent/utils-support-ssh-starter/src/main/java/com/chua/ssh/support/parser/ShellMethodServerHandler.java |
| com.chua.common.support.service.RemoteServiceManager | - | -（消费） | utils-support-ssh-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-network-parent/utils-support-ssh-starter/src/main/java/com/chua/ssh/support/service/SshRemoteServiceManager.java |
| SshAuthProvider | - | -（消费） | utils-support-ssh-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-network-parent/utils-support-ssh-starter/src/main/java/com/chua/ssh/support/client/SshAuthProvider.java、utils-support-parent-starter/utils-support-network-parent/utils-support-ssh-starter/src/main/java/com/chua/ssh/support/client/SshAuthProvider.java |

## 4. 任务：已完成

- ~~SSH 认证 SPI 与 ssh-agent 支持：`SshAuthProvider` 门户（password/public-key/ssh-agent/none）+ `SshAuthContext` + `SshClient`/`SftpClient` 按类型经 SPI 挂载；恢复丢失的 `SshSessions` 源码并新增 agent 重载~~（2026-12-14，证据：`mvn -o install` EXIT=0；SPI 探针 12/12；编码 BOM=0/NOT_UTF8=0/FFFD=0；真链路：产品探针经真实 OpenSSH sshd 密码/公钥两路 PASS、免密走认证失败口径、原生 ssh-agent 链路 PASS；MINA 无 Windows 命名管道客户端故产品 ssh-agent 在 Windows 原生环境不可达，Unix/WSL 路径未实测）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~前端五种登录方式浏览器验收与后端写路径补验~~（2026-12-15，证据：`D:\ch\验收报告\07-平台能力\主机资产SSH认证\主机资产SSH认证.md` 第 4 节；`write-results.json` 10/10、`cleanup-results.json` 10/10；产品 ssh-agent 在 Windows 原生环境仍受命名管道限制，未实测）
- ~~Linux 真 Unix 域套接字产品级 ssh-agent 真登录（AF_UNIX 传输修复）~~（2026-12-15，证据：`mvn -o install` EXIT=0；Linux 探针 `LINUX-AGENT-PROBE PASS`（`exec-whoami`/`exec-echo`/`no-temp-keyfile`，sshd 日志 `Accepted publickey ... ED25519 SHA256:9Nq5...`）；本机 MSYS2 桥接套接字仍 Connection refused，符合预期）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：PasswordAuthProvider、SftpBackupUploader、SftpConfigSaveOrLoader、SftpFileClientSpi、SftpPolledDirectory、ShellMethodServerHandlerParser
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：MINA `UnixAgentFactory` 只读 `SSH_AUTH_SOCK`、其 `unix.AgentClient` 依赖 APR 原生库（无 APR 直接抛 `Error loading Apache Portable Runtime`）；会话级 `setKeyIdentityProvider(wrapIdentities(...))` 不在装配迭代器路径上，agent 身份会被整体忽略——正解是把 `JdkUnixAgentFactory` 装到 `FactoryManager` 上由工厂注入。SPI 别名大小写不敏感，索引行与 `@Spi` 必须对齐；`SshSessions` 源码曾仅存在于 jar，已恢复。
- 最近一次大任务结论：2026-12-15 Linux 真 Unix 域套接字产品级 ssh-agent 真登录通过（`LINUX-AGENT-PROBE PASS`，sshd `Accepted publickey`）；Windows 原生/MSYS2 桥接套接字仍不可达（Connection refused，如实标注）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
