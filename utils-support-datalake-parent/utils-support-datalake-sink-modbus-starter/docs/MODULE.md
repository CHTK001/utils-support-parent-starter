模块：utils-support-datalake-sink-modbus-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-modbus-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：基于 j2mod 的 Modbus 客户端与服务端：客户端与服务端均通过 ModbusClient / ModbusServer SPI 暴露
        modbus-tcp、modbus-udp、modbus-rtu、modbus-ascii 四种实现，协议由 ModbusSetting 选择；
        TCP/UDP 服务端同时注册到 common-starter 的 Server SPI。（utils-support-datalake-sink-modbus-starter，utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-modbus-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、16 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.network.server.Server、com.chua.datalake.support.spi.collection.ActiveCollector、com.chua.datalake.support.spi.collection.PassiveCollector、com.chua.modbus.support.ModbusClient、com.chua.modbus.support.server.ModbusServer；消费 SPI：ModbusClient、ModbusServer
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.network.server.Server（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.collection.ActiveCollector（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.collection.PassiveCollector（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引；`ModbusPassiveCollectorPortalTest` 1/1（真实 TCP 从站：写 2 寄存器 → 2 条事件各自地址/值、越界写被拒且不产事件、线圈区事件、状态计数、stop 后端口释放） |
| 数据区写入事件装饰（被动采集底座） | 支持 | `ListeningModbusDataStore`：读直通、写成功后回调，失败写不触发；j2mod 过程映像按单元逐个写，事件粒度为单个寄存器/位 |
| SPI 实现组 com.chua.modbus.support.ModbusClient（8 个实现） | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.modbus.support.server.ModbusServer（4 个实现） | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.Server | modbus | com.chua.modbus.support.server.ModbusTcpServer | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.Server | modbus-tcp | com.chua.modbus.support.server.ModbusTcpServer | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.Server | modbus-udp | com.chua.modbus.support.server.ModbusUdpServer | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | modbus | com.chua.modbus.support.collector.ModbusActiveCollector | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.PassiveCollector | modbus | com.chua.modbus.support.collector.ModbusPassiveCollector | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector 索引登记；`ModbusPassiveCollectorPortalTest` 真实 TCP 回环 1/1（寄存器/线圈写入→事件、越界写不产事件） |
| com.chua.modbus.support.ModbusClient | modbus-rtu | com.chua.modbus.support.client.ModbusRtuClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | rtu | com.chua.modbus.support.client.ModbusRtuClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus-ascii | com.chua.modbus.support.client.ModbusRtuClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | ascii | com.chua.modbus.support.client.ModbusRtuClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus-tcp | com.chua.modbus.support.client.ModbusTcpClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus | com.chua.modbus.support.client.ModbusTcpClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus-udp | com.chua.modbus.support.client.ModbusUdpClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | udp | com.chua.modbus.support.client.ModbusUdpClient | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-rtu | com.chua.modbus.support.server.ModbusRtuServer | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-ascii | com.chua.modbus.support.server.ModbusRtuServer | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-tcp | com.chua.modbus.support.server.ModbusTcpServer | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-udp | com.chua.modbus.support.server.ModbusUdpServer | utils-support-datalake-sink-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| ModbusClient | - | -（消费） | utils-support-datalake-sink-modbus-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-modbus-starter/src/main/java/com/chua/modbus/support/ModbusClient.java |
| ModbusServer | - | -（消费） | utils-support-datalake-sink-modbus-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-datalake-parent/utils-support-datalake-sink-modbus-starter/src/main/java/com/chua/modbus/support/server/ModbusServer.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：datalake 采集契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）
- ~~Modbus 被动采集器（从站被写入 → 管线）~~（2026-12-16，证据：新增 `ListeningModbusDataStore`（读直通/写成功后回调，失败写不触发）与 `ModbusPassiveCollector`（`@Spi("modbus")`，`PassiveCollector` + `ConfigurableCollector`，host 缺省 127.0.0.1、port 502、tcp/udp、unitId、source、dataSize）；索引 `META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector`；`ModbusPassiveCollectorPortalTest` 1/1（真实 TCP 从站与本模块客户端：写 2 寄存器→2 条事件各自地址/值、越界写被拒且零事件、单线圈→coil 区事件、received/delivered=3、stop 后连接或写入失败）；模块全量测试 11/11 BUILD SUCCESS（active 2 + passive 1 + client 3 + server 5））

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ModbusActiveCollector、ModbusPassiveCollector（被动：本进程做从站，写入事件投递管线）、ListeningModbusDataStore（数据区写入事件装饰）、ModbusTcpClient、ModbusTcpServer、ModbusUdpServer
- 被动采集口径（2026-12-16）：j2mod 过程映像按单元逐个写数据区（`setRegister`/`setCoil` 每次 1 个），因此「设备一次写 2 个寄存器」会产生 2 条事件（各自 `_modbus_address` 与单元素 `values`），不做窗口合并；只监听**成功**写入，越界等被拒绝的写不产事件。缺省监听 127.0.0.1（回环安全阀），局域网接入需显式配 host。
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
