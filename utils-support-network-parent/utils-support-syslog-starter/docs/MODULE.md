模块：utils-support-syslog-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-syslog-starter｜构建：pom.xml｜最后更新：2026-12-19

## 1. 模块说明

- 一句话定位：系统日志模块，提供跨平台（Windows/Linux/macOS）系统日志检索与实时监听功能。
        主要功能：
        - 通配符搜索：支持 glob 模式匹配系统日志条目
        - 实时监听：PolledDirectory 轮询实时推送新增日志（替代 tail -f）
        - Windows：通过 Java 25 FFM API 直调 advapi32 Event Log API
        - Linux：通过 FFM 调用 libsystemd journald API，回退 /var/log 文件读取
        - macOS：通过 ProcessBuilder 调用 log show 命令，回退 /var/log 文件读取
        - ResourceProvider 集成：支持 syslog: 协议统一查询
        - SPI 可扩展：自定义 SystemLogProvider 实现（utils-support-syslog-starter，utils-support-parent-starter/utils-support-network-parent/utils-support-syslog-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口（PolledDirectory，别名 syslog）
- 协作契约：提供 SPI：com.chua.common.support.lang.directory.PolledDirectory、SystemLogProvider（同包扫描）；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.filesystem.log.support.spi.impl | 支持 | 源码包 com.chua.filesystem.log.support.spi.impl（3 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.filesystem.log.support.bridge | 支持 | 源码包 com.chua.filesystem.log.support.bridge（3 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.filesystem.log.support.model | 支持 | 源码包 com.chua.filesystem.log.support.model（3 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| SystemLogProvider | linux | com.chua.filesystem.log.support.spi.impl.LinuxJournaldProvider | utils-support-syslog-starter | 支持（已注册，同包扫描） | `@Spi("linux")`；无索引，靠同包扫描 |
| SystemLogProvider | macos | com.chua.filesystem.log.support.spi.impl.MacOSUnifiedLogProvider | utils-support-syslog-starter | 支持（已注册，同包扫描） | `@Spi("macos")`；同上 |
| SystemLogProvider | windows | com.chua.filesystem.log.support.spi.impl.WindowsEventLogProvider | utils-support-syslog-starter | 支持（已注册，同包扫描） | `@Spi("windows")`；同上 |
| com.chua.common.support.lang.directory.PolledDirectory | syslog | com.chua.filesystem.log.support.polling.SyslogPolledDirectory | utils-support-syslog-starter | 支持（注册；需 getNewExtension 带 source/pattern/minLevel/interval） | META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory 索引（2026-12-19 补齐）；此前实现了接口但无索引，SPI 取不到 |

## 4. 任务：已完成

- ~~按能力族归位父模块：filesystem → network（系统日志属网络协议，保持未登记）~~（2026-12-17，证据：`mvn -o compile` EXIT=0）

- ~~补登记 SyslogPolledDirectory 的 PolledDirectory SPI 索引~~（2026-12-19，证据：`mvn -o compile` EXIT=0；索引文件已建，缺省名 syslog）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.filesystem.log.support.bridge、com.chua.filesystem.log.support.model、com.chua.filesystem.log.support.spi.impl
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
