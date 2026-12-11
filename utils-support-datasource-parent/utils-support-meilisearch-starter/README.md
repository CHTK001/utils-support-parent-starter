# utils-support-meilisearch-starter

> Meilisearch 全文搜索适配：数据源中心管理面（索引 / 文档 / 搜索），**纯 HTTP 实现**，零第三方 SDK。
>
> 版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.meilisearch.support`

---

## 1. 定位

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 实现 | `MiddlewareClientProvider` SPI（SPI 名 `meilisearch`）——数据源中心的「管理面」接入 | 不是 `Engine`：不提供 Lambda ORM，也没有 `DataSink` |
| 通道 | JDK `HttpClient` 直连 Meilisearch REST（`/health`、`/indexes`、`/indexes/{uid}/search`） | 不引官方 Java SDK（本仓离线依赖仓里只有 metadata、没有 jar） |
| 凭据 | 数据源**密码字段**承载 masterKey / API Key（`Authorization: Bearer`） | 不支持只读受限 Key 的权限细分 |
| 场景 | 在数据源中心浏览索引、看文档、按关键词搜索 | 不做批量导入/索引设置变更（只读） |

## 2. 使用

数据源中心新建数据源：类型 `meilisearch`、地址 `host:7700`、密码填 masterKey；索引名填在各数据源的 `database` 字段。

查询表达式：

| 表达式 | 行为 |
| --- | --- |
| `indexes` | 列出索引（uid / primaryKey / 创建与更新时间） |
| `stats` | 当前索引的文档数、是否建索引中、字段分布 |
| 其它任意文本 | 在当前索引里做关键词搜索（`POST /indexes/{uid}/search`） |

左侧树：顶层 = 索引，子节点 = 该索引的前 50 条文档 id；点文档可看完整 JSON。

## 3. 边界

| 项 | 说明 |
| --- | --- |
| 只读 | 不提供新增/删除文档、索引设置变更 |
| 搜索参数 | 只传 `q` + `limit`；分页/过滤/排序未开放 |
| 列名 | 搜索结果列取命中文档的键并集（文档结构不固定） |
| 失败语义 | 连接失败 `test` 返回 `connected=false` + 原因；查询失败写入 `message`，不抛异常 |
| 未实测 | 本机无 Meilisearch 实例，真实索引/搜索链路未联调；单测用本地 HTTP 桩 |

## 4. 构建

```bash
mvn -o clean test -pl utils-support-datasource-parent/utils-support-meilisearch-starter \
  -Dmaven.test.skip=false -DskipTests=false
```

门户测试 `MeilisearchClientProviderTest`（7/7）：健康检查 + Bearer、索引列表、文档子节点、queries 三分支（indexes/stats/关键词）、文档详情、不可达降级、SPI 索引与元数据。
