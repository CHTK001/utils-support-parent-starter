模块：utils-support-pay-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：支付通道 SPI 契约（`com.chua.payment.spi.PaymentChannel` + 配置/请求/结果/扫码 + `PaymentChannels` 门户），六 IJPay 实现模块只依赖本契约；spring 侧经 `PaymentChannelBridge` 消费。
- 依赖方向：上游（本模块依赖 `utils-support-common-starter`）／下游（六 IJPay 实现模块、`spring-api-support-common-payment-starter`）
- 边界：归本模块——契约、通道配置、门户解析、钱包形状适配器；不归——订单编排/状态机/回调收口/钱包余额变动（spring 支付业务，见规则.md R1/R2）
- 装配入口：无 Spring 装配（纯 SPI 契约）；实现经 `META-INF/extensions/com.chua.payment.spi.PaymentChannel` 索引 + `@Spi` 注册
- 协作契约（与相邻模块）：`PaymentChannels.channelOf/get` 按别名取实现并显式失败（不静默回落）；钱包 `pay/refund` 只回报需 spring 执行，不伪造到账

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 契约与门户取用 | 支持 | `PaymentChannels.extensions/get/channelOf` 真探针 11 项（七别名全命中、未知识别显式失败）；IJPay 3.0.0 单源于 `utils-support-pay-parent/pom.xml` dependencyManagement |
| 钱包形状适配 | 支持 | `WalletPaymentChannel`（`@Spi wallet`）只声明 WALLET/BALANCE 与扫码地址，`pay/refund` 回报需 spring 执行，不动余额 |
| 真实资金链路 | 未实测 | 无各渠道生产凭据时只验发现/类型/子类型，不下单、不标支持 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.payment.spi.PaymentChannel | wallet | com.chua.payment.spi.impl.WalletPaymentChannel | utils-support-pay-starter | 支持 | 索引 `META-INF/extensions/com.chua.payment.spi.PaymentChannel` 登记 wallet；探针 `get(wallet)` 命中 |
| com.chua.payment.spi.PaymentChannel | wx/wechat | com.chua.pay.wechat.support.WechatPaymentChannel | utils-support-pay-wechat-starter | 支持 | 索引登记 wx/wechat；探针双别名命中且 `supports(WECHAT,NATIVE)=true` |
| com.chua.payment.spi.PaymentChannel | ali/alipay | com.chua.pay.alipay.support.AlipayPaymentChannel | utils-support-pay-alipay-starter | 支持 | 索引登记 ali/alipay；探针需 alipay-sdk-java 在 classpath（IJPay-AliPay 传递 4.40.1067）才实例化，缺 SDK 时 `ServiceProvider` 静默跳过整实现 |
| com.chua.payment.spi.PaymentChannel | unionpay/union | com.chua.pay.unionpay.support.UnionPayPaymentChannel | utils-support-pay-unionpay-starter | 支持 | 索引登记 unionpay/union；探针 `get(unionpay)` 命中 |
| com.chua.payment.spi.PaymentChannel | jd/jdpay | com.chua.pay.jdpay.support.JdPayPaymentChannel | utils-support-pay-jdpay-starter | 支持 | 索引登记 jd/jdpay；探针 `get(jd)` 命中 |
| com.chua.payment.spi.PaymentChannel | paypal | com.chua.pay.paypal.support.PayPalPaymentChannel | utils-support-pay-paypal-starter | 支持 | 索引登记 paypal；探针 `get(paypal)` 命中 |
| com.chua.payment.spi.PaymentChannel | qq/qqpay | com.chua.pay.qq.support.QqPaymentChannel | utils-support-pay-qq-starter | 支持 | 索引登记 qq/qqpay；探针 `get(qq)` 命中（真实坐标 IJPay-QQ，非 IJPay-QQPay） |

## 4. 任务：已完成

- ~~README 建设：契约方法表、配置载体、门户用法与扩展索引~~（2026-12-15，证据：README.md 与 `PaymentChannel`/`PaymentChannels`/`WalletPaymentChannel` 源码逐项核对；编码 BOM=0/FFFD=0）

- ~~MODULE.md 建架并回填支付 SPI 结论~~（2026-12-15，证据：真探针 11 项 EXT 全集含 ALI/ALIPAY；七模块 compile+install EXIT=0；spring payment compile EXIT=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实资金小额验证（原因：缺各渠道生产凭据；前置：商户凭据到位后逐渠道小额下单/查单/关单/退款）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`PaymentChannel`、`PaymentChannelConfig`、`PaymentChannels`、`WalletPaymentChannel`
- 当前有效口径：契约在 utils、执行在 IJPay 实现、编排与余额在 spring（2026-12-15 定版，覆盖 2026-12-02 旧口径）；IJPay 3.0.0 版本单源在 pay-parent 根 POM
- 易踩坑：支付宝实现类加载依赖 `com.alipay.sdk:alipay-sdk-java`（IJPay-AliPay 传递），classpath 缺 SDK 时整实现被 SPI 静默跳过、别名缺失（探针已复现）；`supports` 子类型敏感，空子类型对多数渠道返回 false 是语义不是缺陷；钱包适配器禁止冒充到账
- 最近一次大任务结论：2026-12-15 支付 SPI 归 utils 落地复核（证据：双边 compile EXIT=0、门户探针 11/11、编码 BOM=0/NOT_UTF8=0/FFFD=0）
