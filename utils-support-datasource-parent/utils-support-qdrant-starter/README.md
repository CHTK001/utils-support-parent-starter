# utils-support-qdrant-starter

> Qdrant 向量库适配：数据源中心管理面（集合 / 点位浏览），**纯 HTTP 实现**，零第三方 SDK。
>
> 版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.qdrant.support`

---

## 1. 定位

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 实现 | `MiddlewareClientProvider` SPI（SPI 名 `qdrant`）——管理面浏览 | 不是 `Engine`；不提供向量检索 API |
| 能力 | 集合列表、集合配置（维度/距离/点数）、前 N 个点位（scroll）、点位详情 | **不支持按文本检索**：Qdrant 搜索必须提交向量，文本需 embedding 服务 |
| 通道 | JDK `HttpClient`（`/collections`、`/collections/{name}`、`/points/scroll`） | 不引官方客户端（离线依赖仓无制品） |
| 凭据 | 数据源密码字段承载 API Key，走 `api-key` 请求头 | 不支持 TLS 证书配置 |

## 2. 使用

数据源中心新建：类型 `qdrant`、地址 `host:6333`、密码填 API Key；集合名填在 `database` 字段。

| 表达式 | 行为 |
| --- | --- |
| `collections` | 集合列表 |
| `info` | 当前集合配置（status / points_count / vectors_count / vector_size / distance） |
| `points` | 当前集合前 N 个点位（id + payload，不含向量） |
| 其它文本 | 明确返回「不支持按文本检索」并给出可用表达式 |

左侧树：顶层=集合，子节点=前 50 个点位 id；点开看完整 payload（美化 JSON）。

## 3. 边界

| 项 | 说明 |
| --- | --- |
| 检索 | 不做向量搜索：需要 embedding 把文本转向量，属本模块之外 |
| 写入 | 不做新增/删除点位、不建/删集合 |
| 列名 | 点位行取 payload 键并集（字段不固定） |
| 失败语义 | 连接失败返回 `connected=false` + 原因；查询失败写 `message`，不抛异常 |
| 未实测 | 本机无 Qdrant 实例，真实链路未联调；单测用本地 HTTP 桩 |

## 4. 构建

```bash
mvn -o clean test -pl utils-support-datasource-parent/utils-support-qdrant-starter \
  -Dmaven.test.skip=false -DskipTests=false
```

门户测试 `QdrantClientProviderTest`（7/7）：连接 + api-key、集合列表、scroll 点位（不拉向量）、查询三分支与文本检索拒绝、点位详情、不可达降级、SPI 与能力声明。
