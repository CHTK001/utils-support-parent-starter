模块：utils-support-pay-alipay-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent/utils-support-pay-alipay-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：支付宝 IJPay 实现（电脑网站/手机网站/APP/当面付），只依赖支付 SPI 契约。
- 依赖方向：上游（`utils-support-pay-starter`、IJPay-AliPay 3.0.0，其传递 `com.alipay.sdk:alipay-sdk-java` 4.40.1067）／下游（spring-api-support-common-payment-starter 经桥接消费）
- 边界：归本模块——支付宝渠道执行；不归——订单编排与台账（spring 支付业务）
- 装配入口：无 Spring 装配；经索引（ali/alipay）+ `@Spi({"ali","alipay"})` 注册
- 协作契约（与相邻模块）：IJPay 静态 API + ThreadLocal 配置策略，桥接负责配置搬运

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 渠道发现 | 支持 | 探针双别名命中（classpath 含 alipay-sdk-java 时）；缺 SDK 时整实现被 SPI 静默跳过 |
| 真实下单/退款 | 未实测 | 缺商户生产凭据与私钥，不标支持 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.payment.spi.PaymentChannel | ali/alipay | com.chua.pay.alipay.support.AlipayPaymentChannel | utils-support-pay-alipay-starter | 支持 | 索引登记 ali/alipay；真探针（补 alipay-sdk 后）双命中 |

## 4. 任务：已完成

- ~~README 建设：四类支付分派、凭据项与网关口径~~（2026-12-15，证据：README.md 与 `AlipayPaymentChannel` 源码逐项核对；编码 BOM=0/FFFD=0）

- ~~MODULE.md 建架并回填~~（2026-12-15，证据：compile+install EXIT=0；定位缺 SDK 静默跳过根因）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 真实资金小额验证（原因：缺生产凭据；前置：商户凭据到位且宿主 classpath 带 alipay-sdk-java）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`AlipayPaymentChannel`
- 当前有效口径：IJPay 3.0.0 单源；`supports` 接受 WEB/WAP/APP/FACE_TO_FACE/SANDBOX 子类型
- 易踩坑：类加载依赖 `com.alipay.api.*`（alipay-sdk-java），缺失时 `NoClassDefFoundError` 被 SPI 静默跳过，别名整组消失——排查先看 classpath 再查索引
- 最近一次大任务结论：2026-12-15 支付 SPI 归 utils 复核（证据见 utils-support-pay-starter §7）
