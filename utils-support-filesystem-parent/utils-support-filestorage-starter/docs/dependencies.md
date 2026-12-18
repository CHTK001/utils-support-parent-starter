# utils-support-filestorage-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-filestorage"]
  UP0["utils-support-common"] --> CUR
  UP1["utils-support-image"] --> CUR
  CUR --> DOWN0["utils-support-cad"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | compile |  |
| `com.chua:utils-support-image-starter` | compile |  |
| `org.apache.commons:commons-compress` | compile |  |
| `org.tukaani:xz` | compile |  |
| `org.xerial.snappy:snappy-java` | compile |  |
| `com.github.luben:zstd-jni` | compile |  |
| `org.brotli:dec` | compile |  |
| `org.xerial:sqlite-jdbc` | compile |  |
| `org.apache.poi:poi` | compile |  |
| `org.apache.poi:poi-scratchpad` | compile |  |
| `com.twelvemonkeys.imageio:imageio-psd` | compile |  |
| `com.drewnoakes:metadata-extractor` | compile |  |
| `org.duckdb:duckdb_jdbc` | compile |  |
| `org.apache.avro:avro` | compile |  |
| `org.benf:cfr` | compile |  |

## 下游（同仓反向依赖本模块）

- `utils-support-cad-starter`

## 归类

- 同仓内部：`utils-support-common-starter`、`utils-support-image-starter`
- 外部基础 starter：无
- 第三方：`org.apache.commons:commons-compress`、`org.tukaani:xz`、`org.xerial.snappy:snappy-java`、`com.github.luben:zstd-jni`、`org.brotli:dec`、`org.xerial:sqlite-jdbc`、`org.apache.poi:poi`、`org.apache.poi:poi-scratchpad`、`com.twelvemonkeys.imageio:imageio-psd`、`com.drewnoakes:metadata-extractor`、`org.duckdb:duckdb_jdbc`、`org.apache.avro:avro`、`org.benf:cfr`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
