模块：utils-support-tencent-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-cloud-parent/utils-support-tencent-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：微信支付渠道实现：基于 WxJava 的 WxPayService 提供 PaymentChannel(SPI=tenpay)（utils-support-tencent-starter，utils-support-parent-starter/utils-support-cloud-parent/utils-support-tencent-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、1 条实现登记
- 协作契约：提供 SPI：com.chua.payment.spi.PaymentChannel；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.payment.spi.PaymentChannel（1 个实现） | 支持 | META-INF/extensions/com.chua.payment.spi.PaymentChannel 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.payment.spi.PaymentChannel | tenpay | com.chua.tencent.support.payment.TenpayProvider | utils-support-tencent-starter | 支持 | META-INF/extensions/com.chua.payment.spi.PaymentChannel 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~WxJava 升级：`weixin-java-pay` 4.7.3.B → 4.8.7.B（与 API 根 POM 同批）~~（2026-12-15，证据：`javap` 核对 `TenpayProvider` 用到的 `WxPayService`/`WxPayUnifiedOrderRequest`/`BaseWxPayResult` 等签名在 4.8.7.B 全保留且均为 major 52；制品已入本地仓；`mvn -o clean compile` EXIT=0；改动文件 BOM=0/FFFD=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：TenpayProvider
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
