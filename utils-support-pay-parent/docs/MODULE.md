模块：utils-support-pay-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-pay-parent｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：支付渠道 SPI 与 IJPay 实现的分组父模块（packaging=pom），只做模块聚合与 IJPay 版本单源管理，不含代码。
- 依赖方向：上游（本模块依赖）无；下游为 7 个子 starter，均只依赖 `utils-support-pay-starter` 契约。
- 边界：归本模块的是「支付渠道 SPI 契约与各渠道 IJPay 实现」；不归属本模块的是订单编排、订单状态机、回调收口与钱包余额变动（仍属 `spring-api-support-common-payment-starter`）。
- 装配入口：无（无 `AutoConfiguration`、无 Controller）；SPI 索引在各子模块 `META-INF/extensions`。
- 协作契约（与相邻模块）：spring 侧经 `PaymentChannelBridge` 把商户渠道台账转成 `com.chua.payment.spi.PaymentChannelConfig` 后调用本层实现。
- IJPay 版本：`<ijpay.version>3.0.0</ijpay.version>`，六个渠道制品与 QQ 在 `dependencyManagement` 单源管理；QQ 真实坐标是 `IJPay-QQ`（`IJPay-QQPay` 不存在，Maven 中央仓 404）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 子模块聚合（7 个子 starter 登记在 `<modules>`） | 支持 | `utils-support-pay-parent/pom.xml` 的 `<modules>` 与根 POM 已登记该父模块 |
| IJPay 版本单源管理 | 支持 | 同 POM 的 `dependencyManagement` 六个条目均引用 `${ijpay.version}` |
| 契约下沉（SPI 不进 spring 业务模块） | 支持 | spring 侧旧 `channel` 包已删除，grep `com.chua.payment.support.channel.` = 0 |
| 真实资金渠道验收 | 未实测 | 各渠道生产凭据未到位（官方/服务商凭据是前置条件），本轮只验 SPI 目录与实现可加载 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| - | - | - | 本模块 | 不支持 | 聚合父模块，无源码、无 SPI 索引（`utils-support-pay-parent` 下仅 `pom.xml` 与 `docs/`） |

## 4. 任务：已完成

- ~~支付 SPI 与 IJPay 实现分组落地~~（2026-12-15，证据：7 子模块离线 `mvn -o install` 全 SUCCESS；`temp/payment-ui-accept/spi-probe-result.txt` 16/16 与 7/7 实现可加载）
- ~~IJPay 依赖入离线仓~~（2026-12-15，证据：`D:\maven-repo\com\github\javen205\{IJPay-Core,WxPay,AliPay,UnionPay,JDPay,PayPal,QQ}\3.0.0` 及 hutool/zxing/jcommander/dom4j 传递件）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 各渠道真实资金闭环（下单→回调→退款）未验收：前置条件是微信/支付宝/银联/京东/PayPal/QQ 的生产或沙箱凭据到位，未到位不得标「支持」。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：本模块只有 POM；契约入口见 `utils-support-pay-starter` 的 `com.chua.payment.spi.PaymentChannels`。
- 当前有效口径：支付 SPI 归 utils 层（2026-12-15 用户定版），覆盖 2026-12-02「支付归 API 层」的旧口径；已在 `规则.md` 与 utils `AGENTS.md` 同步。
- 易踩坑：IJPay 制品会把 hutool、zxing、jcommander、dom4j、bcprov、okhttp-jvm、minio 等传递依赖带进部署 lib，只换 pay jar 会 CNFE；`IJPay-QQPay` 是错误坐标名。
- 最近一次大任务结论：契约与六渠道实现完成编译与 SPI 目录验证；spring 侧改为消费契约并已部署 19127（health 200），渠道资金链路未实测。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
