# utils-support-multipart-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-multipart"]
  UP0["utils-support-common"] --> CUR
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `org.apache.commons:commons-fileupload2-jakarta` | compile |  |
| `org.apache.commons:commons-fileupload2-core` | compile |  |
| `jakarta.servlet:jakarta.servlet-api` | provided |  |

## 下游（同仓反向依赖本模块）

无（同仓无模块直接依赖本模块）。

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：`org.apache.commons:commons-fileupload2-jakarta`、`org.apache.commons:commons-fileupload2-core`、`jakarta.servlet:jakarta.servlet-api`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
