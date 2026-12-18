# utils-support-filesystem-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-filesystem"]
  UP0["utils-support-common"] --> CUR
  CUR --> DOWN0["utils-support-core-parent"]
  CUR --> DOWN1["utils-support-filesearch"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `net.lingala.zip4j:zip4j` | compile |  |
| `org.yaml:snakeyaml` | compile |  |
| `org.apache.commons:commons-compress` | compile |  |
| `org.tukaani:xz` | compile |  |
| `com.github.junrar:junrar` | compile |  |
| `com.fasterxml.jackson.dataformat:jackson-dataformat-smile` | compile |  |
| `com.fasterxml.jackson.dataformat:jackson-dataformat-toml` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-core-parent`
- `utils-support-filesearch-starter`

## 归类

- 同仓内部：`utils-support-common-starter`
- 外部基础 starter：无
- 第三方：`net.lingala.zip4j:zip4j`、`org.yaml:snakeyaml`、`org.apache.commons:commons-compress`、`org.tukaani:xz`、`com.github.junrar:junrar`、`com.fasterxml.jackson.dataformat:jackson-dataformat-smile`、`com.fasterxml.jackson.dataformat:jackson-dataformat-toml`、`org.junit.jupiter:junit-jupiter`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
