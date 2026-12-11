# utils-support-weaviate-starter

> Weaviate 向量库适配：数据源中心管理面（类 / 对象浏览），**纯 HTTP 实现**，零第三方 SDK。
>
> 版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.weaviate.support`

---

## 1. 定位

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 实现 | `MiddlewareClientProvider` SPI（SPI 名 `weaviate`）——管理面浏览 | 不是 `Engine`；不提供向量检索 API |
| 能力 | 类列表（schema）、类属性定义、前 N 个对象（含 properties）、对象详情 | **不支持按文本检索**：相似度搜索走 GraphQL（`nearText`/`nearVector`），依赖向量化模块 |
| 通道 | JDK `HttpClient`（`/v1/meta`、`/v1/schema`、`/v1/objects`） | 不引官方客户端（离线依赖仓无制品） |
| 凭据 | 数据源密码字段承载 API Key（Weaviate Cloud 走 `Bearer`）；本地无鉴权时不发头 | 不支持 OIDC 细粒度权限 |

## 2. 使用

数据源中心新建：类型 `weaviate`、地址 `host:8080`（Cloud 地址填全域名:443）、密码填 API Key；类名填在 `database` 字段。

| 表达式 | 行为 |
| --- | --- |
| `classes` | schema 里的类列表（class / vectorizer / description） |
| `info` | 当前类的属性定义（property / dataType） |
| `objects` | 当前类前 N 个对象（id + properties） |
| 其它文本 | 明确返回「不支持按文本检索」并给出可用表达式 |

左侧树：顶层=类，子节点=前 50 个对象 id；点开看完整对象（含 vector，若存在）。

## 3. 边界

| 项 | 说明 |
| --- | --- |
| 检索 | 不做相似度搜索：GraphQL + 向量化模块不在管理台能力范围 |
| 写入 | 不做对象新增/删除、不建/删类 |
| 列名 | 对象行取 properties 键并集（字段不固定） |
| 失败语义 | 连接失败返回 `connected=false` + 原因；查询失败写 `message`，不抛异常 |
| 未实测 | 本机无 Weaviate 实例，真实链路未联调；单测用本地 HTTP 桩 |

## 4. 构建

```bash
mvn -o clean test -pl utils-support-datasource-parent/utils-support-weaviate-starter \
  -Dmaven.test.skip=false -DskipTests=false
```

门户测试 `WeaviateClientProviderTest`（7/7）：meta + Bearer、类列表、对象子节点、查询三分支与文本检索拒绝、对象详情、不可达降级、SPI 与元数据。
