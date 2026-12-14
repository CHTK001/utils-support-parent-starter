模块：utils-support-modbus-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-modbus-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：基于 j2mod 的 Modbus 客户端与服务端：客户端与服务端均通过 ModbusClient / ModbusServer SPI 暴露
        modbus-tcp、modbus-udp、modbus-rtu、modbus-ascii 四种实现，协议由 ModbusSetting 选择；
        TCP/UDP 服务端同时注册到 common-starter 的 Server SPI。（utils-support-modbus-starter，utils-support-parent-starter/utils-support-network-parent/utils-support-modbus-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、16 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.network.server.Server、com.chua.datalake.support.spi.collection.ActiveCollector、com.chua.modbus.support.ModbusClient、com.chua.modbus.support.server.ModbusServer；消费 SPI：ModbusClient、ModbusServer
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.network.server.Server（3 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datalake.support.spi.collection.ActiveCollector（1 个实现） | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引（实现明细见 §3） |
| SPI 实现组 com.chua.modbus.support.ModbusClient（8 个实现） | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.modbus.support.server.ModbusServer（4 个实现） | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.Server | modbus | com.chua.modbus.support.server.ModbusTcpServer | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.Server | modbus-tcp | com.chua.modbus.support.server.ModbusTcpServer | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.Server | modbus-udp | com.chua.modbus.support.server.ModbusUdpServer | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.Server 索引登记；本模块源码含实现类 |
| com.chua.datalake.support.spi.collection.ActiveCollector | modbus | com.chua.modbus.support.collector.ModbusActiveCollector | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.datalake.support.spi.collection.ActiveCollector 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus-rtu | com.chua.modbus.support.client.ModbusRtuClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | rtu | com.chua.modbus.support.client.ModbusRtuClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus-ascii | com.chua.modbus.support.client.ModbusRtuClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | ascii | com.chua.modbus.support.client.ModbusRtuClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus-tcp | com.chua.modbus.support.client.ModbusTcpClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus | com.chua.modbus.support.client.ModbusTcpClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | modbus-udp | com.chua.modbus.support.client.ModbusUdpClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.ModbusClient | udp | com.chua.modbus.support.client.ModbusUdpClient | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.ModbusClient 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-rtu | com.chua.modbus.support.server.ModbusRtuServer | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-ascii | com.chua.modbus.support.server.ModbusRtuServer | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-tcp | com.chua.modbus.support.server.ModbusTcpServer | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| com.chua.modbus.support.server.ModbusServer | modbus-udp | com.chua.modbus.support.server.ModbusUdpServer | utils-support-modbus-starter | 支持 | META-INF/extensions/com.chua.modbus.support.server.ModbusServer 索引登记；本模块源码含实现类 |
| ModbusClient | - | -（消费） | utils-support-modbus-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-network-parent/utils-support-modbus-starter/src/main/java/com/chua/modbus/support/ModbusClient.java |
| ModbusServer | - | -（消费） | utils-support-modbus-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-network-parent/utils-support-modbus-starter/src/main/java/com/chua/modbus/support/server/ModbusServer.java |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~依赖瘦身：datalake 采集契约 optional→provided~~（2026-12-14，证据：全仓 optional-audit 只剩 account→email 正式 optional；`mvn -o -llr clean compile` EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ModbusActiveCollector、ModbusTcpClient、ModbusTcpServer、ModbusUdpServer
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
