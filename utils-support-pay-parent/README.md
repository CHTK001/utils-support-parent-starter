# utils-support-pay-parent

支付渠道的 Maven 聚合模块：一个 SPI 契约模块 + 六个 IJPay 渠道实现 + 一个钱包动账内核。本层只定义「一次支付调用」的通道形状、上游协议调用，以及钱包余额增减/冻结/幂等规则；不含商户台账、订单状态机、回调收口与持久化实现。

## 安装

版本 `4.0.0.51`，要求 JDK 25：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

按需加入渠道实现（每个渠道 starter 只依赖契约模块与对应的 IJPay 制品）：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-pay-wechat-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 模块清单

| 模块 | 职责 | IJPay 制品 |
| --- | --- | --- |
| [utils-support-pay-starter](utils-support-pay-starter/README.md) | SPI 契约、门户 `PaymentChannels`、请求/结果 record、钱包形状实现 | 无 |
| [utils-support-pay-wechat-starter](utils-support-pay-wechat-starter/README.md) | 微信支付 v2/v3 | `IJPay-WxPay` |
| [utils-support-pay-alipay-starter](utils-support-pay-alipay-starter/README.md) | 支付宝网页/手机/APP/当面付 | `IJPay-AliPay` |
| [utils-support-pay-unionpay-starter](utils-support-pay-unionpay-starter/README.md) | 银联网关下单/查单/关单/退款 | `IJPay-UnionPay` |
| [utils-support-pay-jdpay-starter](utils-support-pay-jdpay-starter/README.md) | 京东支付下单/查单/撤销/退款 | `IJPay-JDPay` |
| [utils-support-pay-paypal-starter](utils-support-pay-paypal-starter/README.md) | PayPal Orders 创建/查单/退款 | `IJPay-PayPal` |
| [utils-support-pay-qq-starter](utils-support-pay-qq-starter/README.md) | QQ 钱包统一下单/查单/关单/退款 | `IJPay-QQ` |
| [utils-support-pay-wallet-starter](utils-support-pay-wallet-starter/README.md) | 钱包动账内核：余额增减/冻结/幂等/流水口径，存储经 `WalletStore` SPI 由宿主提供 | 无 |

真实资金需要各渠道生产凭据到位后小额验证；未验证前都按「协议已实现、资金未实测」对待。

## SPI 与应用汇总

| SPI 接口 | 别名 | 实现类 | 所在模块 |
| --- | --- | --- | --- |
| `com.chua.payment.spi.PaymentChannel` | `wx`、`wechat` | `com.chua.pay.wechat.support.WechatPaymentChannel` | pay-wechat |
| 同上 | `ali`、`alipay` | `com.chua.pay.alipay.support.AlipayPaymentChannel` | pay-alipay |
| 同上 | `unionpay`、`union` | `com.chua.pay.unionpay.support.UnionPayPaymentChannel` | pay-unionpay |
| 同上 | `jd`、`jdpay` | `com.chua.pay.jdpay.support.JdPayPaymentChannel` | pay-jdpay |
| 同上 | `paypal` | `com.chua.pay.paypal.support.PayPalPaymentChannel` | pay-paypal |
| 同上 | `qq`、`qqpay` | `com.chua.pay.qq.support.QqPaymentChannel` | pay-qq |
| 同上 | `wallet` | `com.chua.payment.spi.impl.WalletPaymentChannel` | pay-starter |

索引文件统一为各模块 `src/main/resources/META-INF/extensions/com.chua.payment.spi.PaymentChannel`（`别名=实现类全限定名`）。新增渠道必须同时补 `@Spi` 与索引，只加注解不会在运行期被发现。

## 与 spring 支付模块的分工

| 能力 | 归属 |
| --- | --- |
| 通道契约、IJPay 调用、上游报文解析 | 本层（utils） |
| 钱包动账规则：参数校验、金额精度、幂等键、余额增减/冻结/解冻/确认、流水口径 | 本层（`utils-support-pay-wallet-starter` 的 `WalletLedger`） |
| 商户渠道台账、凭据解密、订单编排、状态机、回调收口、对账 | `spring-api-support-common-payment-starter` |
| 钱包余额持久化与事务边界、商户钱包闸门、幂等实现 | 宿主实现 `WalletStore` / `WalletMerchantGate` / `WalletIdempotency` 三个端口 |

`WalletStore`、`WalletMerchantGate`、`WalletIdempotency` 是**宿主实现端口**，不登记 SPI 索引（由部署壳按 Bean 注入），避免在没有持久层的进程里被误取用。

spring 侧经 `PaymentChannelBridge` 把商户渠道台账转成 `PaymentChannelConfig`，再调 `PaymentChannels` 门户，自己不再持有渠道实现。

## 版本与依赖

- IJPay 版本单源在本父 POM 的 `<dependencyManagement>`（`ijpay.version=3.0.0`），渠道子模块只写 GA 不写版本。
- QQ 钱包的真实坐标是 `IJPay-QQ`（不存在 `IJPay-QQPay`）。
- 本层不引入 Spring、数据库驱动或 Web 容器。

## 构建

```bash
mvn -o -pl utils-support-pay-parent -am compile -DskipTests
```

返回 [完整目录](../README.md)。
