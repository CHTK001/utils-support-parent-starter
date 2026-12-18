# utils-support-spring-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-spring"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-network"] --> CUR
  CUR --> DOWN0["utils-support-springboot"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-network-starter` | compile |  |
| `org.springframework:spring-webmvc` | provided |  |
| `org.springframework:spring-tx` | provided |  |
| `org.springframework:spring-context` | provided |  |
| `jakarta.servlet:jakarta.servlet-api` | provided |  |
| `org.junit.jupiter:junit-jupiter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-springboot-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-network-starter`
- 外部基础 starter：无
- 第三方：`org.springframework:spring-webmvc`、`org.springframework:spring-tx`、`org.springframework:spring-context`、`jakarta.servlet:jakarta.servlet-api`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
