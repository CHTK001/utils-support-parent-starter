# utils-support-opensearch-starter

> OpenSearch 搜索适配：数据源中心管理面（索引 / 文档 / 搜索），**纯 HTTP 实现**，零第三方 SDK。
>
> 版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.opensearch.support`

---

## 1. 定位

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 实现 | `MiddlewareClientProvider` SPI（SPI 名 `opensearch`）——管理面接入 | 不是 `Engine`：不提供 Lambda ORM / 原生 SQL |
| 通道 | JDK `HttpClient` 直连 REST（`/_cluster/health`、`/_cat/indices`、`/{index}/_search`） | 不引官方客户端（离线依赖仓无 OpenSearch 制品） |
| 与 ES 模块的关系 | 并存：`elasticsearch-starter` 带 `elasticsearch-java` 客户端做 ORM；本模块只做 OpenSearch 的只读管理面 | 不互相依赖、不共享客户端 |
| 凭据 | 用户名/密码走 HTTP Basic；无账号时按无鉴权实例处理 | 不支持 API Key / 证书双向 TLS 配置 |

## 2. 使用

数据源中心新建：类型 `opensearch`、地址 `host:9200`、账号密码（如有）；索引名填在 `database` 字段。

| 表达式 | 行为 |
| --- | --- |
| `indices` | 列出索引（index / status / health / docs.count / store.size） |
| `health` | 集群健康（cluster_name / status / number_of_nodes / active_shards） |
| 其它任意文本 | 在当前索引做 `query_string` 搜索 |

左侧树：顶层=索引（带文档数估算），子节点=该索引前 50 条文档 `_id`；点文档看 `_source`（美化 JSON）。

## 3. 边界

| 项 | 说明 |
| --- | --- |
| 只读 | 不做索引创建/删除、文档写入 |
| 搜索参数 | 只传 `query_string` + `size`；聚合/排序/分页未开放 |
| 列名 | 结果列取命中文档键并集（字段不固定） |
| 失败语义 | 连接失败返回 `connected=false` + 原因；查询失败写 `message`，不抛异常 |
| 未实测 | 本机无 OpenSearch 实例，真实链路未联调；单测用本地 HTTP 桩 |

## 4. 构建

```bash
mvn -o clean test -pl utils-support-datasource-parent/utils-support-opensearch-starter \
  -Dmaven.test.skip=false -DskipTests=false
```

门户测试 `OpensearchClientProviderTest`（7/7）：集群健康 + Basic 鉴权、索引列表（docs.count 估算）、文档子节点、查询三分支、文档详情、不可达降级、SPI 与元数据。
