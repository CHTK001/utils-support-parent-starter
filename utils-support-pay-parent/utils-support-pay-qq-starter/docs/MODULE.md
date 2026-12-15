模块：utils-support-pay-qq-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-qq-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：QQ 钱包 IJPay 实现（统一下单、查单、关单、退款），只依赖支付 SPI 契约。
- 依赖方向：上游（`utils-support-pay-starter`、IJPay-QQ 3.0.0）／下游（spring-api-support-common-payment-starter 经桥接消费）
- 边界：归本模块——QQ 渠道执行；不归——订单编排与台账（spring 支付业务）
- 装配入口：无 Spring 装配；经索引（qq/qqpay）+ `@Spi({"qq","qqpay"})` 注册
- 协作契约（与相邻模块）：配置由桥接解密搬运

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 渠道发现 | 支持 | 探针 `get(qq)` 命中 |
| 真实下单/退款 | 未实测 | 缺生产凭据，不标支持 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.payment.spi.PaymentChannel | qq/qqpay | com.chua.pay.qq.support.QqPaymentChannel | utils-support-pay-qq-starter | 支持 | 索引登记 qq/qqpay；真探针命中（真实坐标 IJPay-QQ，非 IJPay-QQPay） |

## 4. 任务：已完成

- ~~README 建设：QQ 钱包凭据项、子类型映射与 IJPay-QQ 坐标口径~~（2026-12-15，证据：README.md 与 `QqPaymentChannel` 源码逐项核对；编码 BOM=0/FFFD=0）

- ~~MODULE.md 建架并回填~~（2026-12-15，证据：compile+install EXIT=0；门户探针命中）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实资金小额验证（原因：缺生产凭据；前置：商户凭据到位）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`QqPaymentChannel`
- 当前有效口径：IJPay 3.0.0 单源于 pay-parent 根 POM；执行在 utils、编排在 spring
- 易踩坑：上游坐标是 `IJPay-QQ`，没有 `IJPay-QQPay`，新加依赖别写错
- 最近一次大任务结论：2026-12-15 支付 SPI 归 utils 复核（证据见 utils-support-pay-starter §7）
