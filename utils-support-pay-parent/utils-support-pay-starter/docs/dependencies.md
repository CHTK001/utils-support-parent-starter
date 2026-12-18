# utils-support-pay-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-pay"]
  UP0["utils-support-common"] --> CUR
  CUR --> DOWN0["utils-support-pay-alipay"]
  CUR --> DOWN1["utils-support-pay-jdpay"]
  CUR --> DOWN2["utils-support-pay-paypal"]
  CUR --> DOWN3["utils-support-pay-qq"]
  CUR --> DOWN4["utils-support-pay-unionpay"]
  CUR --> DOWN5["utils-support-pay-wechat"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |

## 下游（同仓反向依赖本模块）

- `utils-support-pay-alipay-starter`
- `utils-support-pay-jdpay-starter`
- `utils-support-pay-paypal-starter`
- `utils-support-pay-qq-starter`
- `utils-support-pay-unionpay-starter`
- `utils-support-pay-wechat-starter`

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：无

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
