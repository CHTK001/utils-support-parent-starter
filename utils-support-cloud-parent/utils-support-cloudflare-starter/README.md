# utils-support-cloudflare-starter

Cloudflare 集成模块：提供基于 **Cloudflare API v4** 的**全量 HTTP 客户端**、**D1（SQLite）查询引擎**与 **DNS 记录管理 SPI**，是 `utils-support-*` 最底层工具库中的纯 Java 模块。

- **坐标**：`com.chua:utils-support-cloudflare-starter:4.0.0.51`（版本随父模块 `utils-support-cloud-parent` 管理）
- **JDK**：25（随仓库根 `java.version=25`）
- **包名**：`com.chua.cloudflare.support`（子包 `api`、`d1`、`dns`）
- **能力起始版本**：4.0.0.42（源码 `@since` 标记）

## 目录

1. [它是什么 / 不是什么](#它是什么--不是什么)
2. [核心 API 与速查表](#核心-api-与速查表)
3. [鉴权与错误模型](#鉴权与错误模型)
4. [分页](#分页)
5. [资源域门面](#资源域门面)
6. [快速开始](#快速开始)
7. [配置项](#配置项)
8. [SPI 扩展点](#spi-扩展点)
9. [构建与依赖](#构建与依赖)
10. [边界：这些能力不在本模块](#边界这些能力不在本模块)

## 它是什么 / 不是什么

| 它是 | 说明 |
|---|---|
| Cloudflare API v4 通用 HTTP 客户端 | `CloudflareClient`：两种鉴权（API Token / 全局 API Key / 用户服务 Key）、JSON 序列化、`result` 字段提取、`success=false` 与 HTTP 错误解析、429/5xx 指数退避重试 |
| 全量端点入口 | `call / callEnvelope / callRaw / callMultipart` 覆盖任意 v4 端点（含分页与原始字节响应），不受门面是否封装限制 |
| 资源域门面 | `zones() / dns() / d1() / kv() / r2() / workers() / pages() / tunnels() / user() / cache()`，各门面只拼路径，统一走同一个客户端 |
| D1 SQLite 查询引擎 | `CloudflareD1Engine`：建表/插入/更新/查询/批量/多语句，支持 `?` 位置参数与 `:name` 命名参数 |
| DNS 记录管理 SPI 实现 | `CloudflareDnsProvider`：A/AAAA/TXT/CNAME 等记录的添加、删除、查询，可用于 ACME DNS-01 验证 |

| 它不是 | 依据 |
|---|---|
| Spring Boot Starter（无自动装配） | `src/main/resources` 下仅有 SPI 注册文件，无 `AutoConfiguration.imports`、无配置键 |
| JDBC 实现 | `D1Statement`、`D1SqlParameter` 等均为自定义 record，未实现任何 `java.sql.*` 接口 |
| 本地 SQLite 驱动 | D1 是 Cloudflare 托管数据库，本模块全程走 HTTPS API，不内嵌 SQLite 文件引擎 |
| 渠道/业务模块 | 属于 `utils-support-*` 最底层工具库，不持有任何业务表与业务规则 |
| R2 对象读写 SDK | R2 门面只覆盖桶管理；对象上传/下载走 R2 的 S3 兼容接口，需要时用独立 R2 SDK |

## 核心 API 与速查表

### 速查表（最常查的 10 个入口）

| # | 需求 | 入口 |
|---|---|---|
| 1 | 构造配置 | `new CloudflareConfig().setToken(...).setAccountId(...)` |
| 2 | 通用 API 调用 | `new CloudflareClient(config)` → `get(path[, params])` / `post` / `put` / `patch` / `delete` / `call(CloudflareRequest)` |
| 3 | 完整响应信封 | `client.callEnvelope(CloudflareRequest.of(method, path[, params], payload))`（含 `errors` / `messages` / `result_info`） |
| 4 | 原始响应 / 上传 | `client.callRaw(...)`、`client.getRaw(...)`、`client.callMultipart(request, body)` |
| 5 | 分页 | `client.page(path[, params])` → `CloudflarePage`；`client.listAll(path[, params])` 自动翻页聚合 |
| 6 | Zone / DNS | `client.zones().list(...)` / `get` / `listDnsRecords` / `addDnsRecord` / `purgeAllCache` |
| 7 | D1 | `client.d1().listDatabases()` / `createDatabase` / `engine("db")` → `execute/query/batch` |
| 8 | KV | `client.kv().listNamespaces()` / `listKeys` / `getValue` / `putValue` / `bulkWrite` |
| 9 | R2 / Workers / Pages / Tunnel | `client.r2()` / `client.workers()` / `client.pages()` / `client.tunnels()` |
| 10 | 用户与 Token | `client.user().listTokens()` / `createToken` / `deleteToken` / `verifyToken` |

### 类一览

| 类 | 职责 |
|---|---|
| `CloudflareConfig` | 配置：token / email+apiKey / userServiceKey / accountId / databaseId / baseUrl / timeoutMs / maxRetries / retryBackoffMs |
| `CloudflareClient` | 全量 HTTP 客户端：鉴权头、超时、重试、信封解析、分页、原始响应、multipart、资源门面访问器 |
| `CloudflarePage` | 列表分页结果（`items` + `result_info`），提供 `page/perPage/totalCount/totalPages/cursor/hasNext` |
| `CloudflareRequest` | 通用调用载体（方法 + 路径 + 查询参数 + 请求体），把 4 个参数收敛为 1 个不可变记录 |
| `CloudflareApiException` | API 失败异常：HTTP 状态码 + `errors` + `messages`，提供 `getFirstErrorCode()` |
| `api.ZoneApi` | Zone 列表/详情/创建/删除、DNS 记录 CRUD、缓存清理、Zone 配置读取与更新 |
| `api.DnsApi` | DNS 便捷层：按域名解析 Zone 后委托 `ZoneApi`，不重复实现记录 CRUD |
| `api.D1Api` | D1 数据库管理（列表/创建/详情/更新/删除/导出），SQL 执行委托 `CloudflareD1Engine` |
| `api.KvApi` | KV 命名空间管理、键列表、取值/写值/删值、批量写/删/取、命名空间改名 |
| `api.R2Api` | R2 桶列表/详情/创建/更新/删除 |
| `api.WorkersApi` | Worker 脚本列表/详情/上传/替换内容/删除、Worker 路由列表/创建/删除 |
| `api.PagesApi` | Pages 项目列表/详情/创建/删除、项目部署列表 |
| `api.TunnelApi` | Cloudflare Tunnel 列表/详情/创建/删除、远端配置读取 |
| `api.UserApi` | 用户信息、API Token 列表/创建/删除/校验 |
| `api.CacheApi` | 缓存语义入口：全清、按 URL/主机/前缀/标签清理、开发模式与缓存级别配置（委托 `ZoneApi`） |
| `CloudflareD1Engine` | D1 引擎：`execute` / `executeNamed` / `query` / `queryNamed` / `batch` / `multi` |
| `D1Statement` | 单条 SQL + 参数（record），`of(sql, params...)` 工厂，`toJson()` 序列化为 `{"sql":..., "params":[...]}` |
| `D1SqlParameter` | 参数绑定（record）：`ofPositional` / `ofNamed`，命名参数按 SQL 中 `:name` 出现顺序展开为数组 |
| `D1Result` | 响应映射（record）：`meta` + 行列表（每行一个列名 Map）+ `success` |
| `D1BatchRequest` | 批量请求体（record）：序列化为 `{"batch": [...]}` |
| `CloudflareDnsProvider` | `DnsProvider` 的 Cloudflare 实现，`@Spi("cloudflare")` |

## 鉴权与错误模型

### 鉴权（按配置自动选择）

| 凭据 | 请求头 | 说明 |
|---|---|---|
| `token` | `Authorization: Bearer <token>` | API Token，推荐方式，优先级最高 |
| `email` + `apiKey` | `X-Auth-Email` + `X-Auth-Key` | 全局 API Key，旧式鉴权 |
| `userServiceKey` | `X-Auth-User-Service-Key` | 用户服务 Key，仅 Zero Trust 部分端点使用 |

三种凭据均缺失时构造 `CloudflareClient` 抛 `AuthenticationException`。统一附加
`Content-Type: application/json`、`Accept: application/json` 与默认 `User-Agent`。

### 错误模型

| 场景 | 行为 |
|---|---|
| HTTP 非 2xx | 抛 `CloudflareApiException`，携带 `status` 与响应体 `errors` / `messages` |
| HTTP 200 但 `success=false` | 同样抛 `CloudflareApiException`（`status=200`） |
| 网络异常 / 超时 | 抛 `CloudflareApiException`（`status=0`），并包装原始异常为 cause |
| 429 / 5xx | 按 `maxRetries` 指数退避重试；有 `Retry-After` 时按该值等待 |
| 4xx 业务错误 | 不重试，直接抛出 |

错误数组统一为 `List<Map<String, Object>>`（含 Cloudflare 的 `code` / `message`），
`getFirstErrorCode()` 取第一条错误码，`getErrorTexts()` / `getMessageTexts()` 归一化为可读文本。

## 分页

Cloudflare 列表端点统一返回 `result` 数组与 `result_info`。本模块用 `CloudflarePage` 打包二者：

```java
CloudflarePage page = client.page("/zones", Map.of("page", "1", "per_page", "20"));
page.items();        // 当前页结果
page.page();         // 当前页码（页码分页）
page.totalPages();   // 总页数
page.totalCount();   // 总条数
page.cursor();       // 游标（游标分页，如 KV keys / R2 buckets）
page.hasNext();      // 是否可继续翻页
```

`client.listAll(path, params)` 自动翻页聚合全部结果，同时兼容两种形态：

- **页码分页**：按 `result_info.total_pages` 递增 `page`；
- **游标分页**：按 `result_info.cursor` 作为下一次 `cursor` 参数，直到为空。

聚合结果去重并保持顺序；翻页有 1000 次上限保护，防止异常端点死循环。

少数端点的 `result` 是对象而非数组（如 R2 桶列表的 `{"buckets": [...]}`），
用 `page(path, params, "buckets")` / `listAll(path, params, "buckets")` 指定结果字段即可。

## 资源域门面

门面只负责拼 Cloudflare 官方端点路径，所有请求都经同一个 `CloudflareClient`
（鉴权、重试、信封解析、错误模型一致）。路径已按 Cloudflare API v4 官方文档核对。

| 门面 | 覆盖端点 |
|---|---|
| `zones()` | `GET/POST/DELETE /zones`、`GET /zones/{id}`、`GET/PATCH /zones/{id}/settings...`、`/zones/{id}/dns_records...`、`POST /zones/{id}/purge_cache` |
| `dns()` | 按域名解析 Zone 后复用 `zones()` 的 DNS 记录 CRUD |
| `d1()` | `GET/POST /accounts/{aid}/d1/database`、`GET/PATCH/DELETE /accounts/{aid}/d1/database/{id}`、`POST .../export`（轮询导出） |
| `kv()` | `GET/POST /accounts/{aid}/storage/kv/namespaces`、`GET/PUT/DELETE .../{id}`、`GET .../{id}/keys`、`GET/PUT/DELETE .../values/{key}`、`PUT .../bulk`、`POST .../bulk/delete`、`POST .../bulk/get` |
| `r2()` | `GET/POST /accounts/{aid}/r2/buckets`、`GET/PATCH/DELETE .../{name}` |
| `workers()` | `GET /accounts/{aid}/workers/scripts`、`GET/PUT/DELETE .../{name}`、`PUT .../{name}/content`、`GET /zones/{zid}/workers/routes`、`POST .../routes`、`DELETE .../routes/{id}` |
| `pages()` | `GET/POST /accounts/{aid}/pages/projects`、`GET/DELETE .../{name}`、`GET .../{name}/deployments` |
| `tunnels()` | `GET/POST /accounts/{aid}/cfd_tunnel`、`GET/DELETE .../{id}`、`GET .../{id}/configurations` |
| `user()` | `GET /user`、`GET/POST /user/tokens`、`DELETE /user/tokens/{id}`、`GET /user/tokens/verify` |
| `cache()` | 缓存语义入口（全清、按 URL/主机/前缀/标签清理、开发模式、缓存级别），委托 `zones()` |

> 说明：门面之外的任意 v4 端点一律用 `call / callEnvelope / callRaw / callMultipart`
> 直接访问，客户端本身不限制端点范围。

## 快速开始

### 1. 添加依赖

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-cloudflare-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

### 2. 通用调用与分页

```java
CloudflareConfig config = new CloudflareConfig()
        .setToken(System.getenv("CF_TOKEN"))
        .setAccountId(System.getenv("CF_ACCOUNT_ID"))
        .setDatabaseId(System.getenv("CF_DB_ID"));

CloudflareClient client = new CloudflareClient(config);

// 单次调用（返回 result 字段）
Object zone = client.get("/zones/023e105f4ecef8ad9ca31a8372d0c353");

// 带查询参数（底层自动 UTF-8 编码）
CloudflarePage zones = client.page("/zones", Map.of("name", "example.com"));

// 自动翻页聚合
List<Map<String, Object>> allZones = client.listAll("/zones", Map.of("per_page", "50"));

// 完整信封（含 errors / messages / result_info）
Map<String, Object> envelope = client.callEnvelope(
        CloudflareRequest.of(
                com.chua.common.support.network.http.HttpMethod.GET, "/zones"));
```

### 3. D1：建表、插入、查询、批量

```java
CloudflareClient client = new CloudflareClient(config);
CloudflareD1Engine engine = client.d1().engine();

engine.execute("CREATE TABLE IF NOT EXISTS users (id INTEGER PRIMARY KEY, name TEXT)");
engine.execute("INSERT INTO users(name) VALUES(?)", "Alice");

List<Map<String, Object>> rows = engine.query("SELECT * FROM users WHERE id = ?", 1);

engine.executeNamed("UPDATE users SET name = :name WHERE id = :id",
        Map.of("name", "Bob", "id", 1));

List<D1Result> results = engine.batch(List.of(
        D1Statement.of("INSERT INTO users(name) VALUES(?)", "Carol"),
        D1Statement.of("INSERT INTO users(name) VALUES(?)", "Dave")));
```

D1 数据库管理：

```java
CloudflarePage databases = client.d1().listDatabases();
Map<String, Object> db = client.d1().createDatabase(Map.of("name", "my-db"));
client.d1().deleteDatabase("db-uuid");
```

### 4. KV：命名空间与键值

```java
KvApi kv = client.kv();

Map<String, Object> ns = kv.createNamespace(Map.of("title", "config"));
String namespaceId = ns.get("id").toString();

kv.putValue(namespaceId, "site", Map.of("value", "prod"));
String value = kv.getValue(namespaceId, "site");   // 原始字节按 UTF-8 返回
kv.listKeys(namespaceId, Map.of("prefix", "site"));
kv.bulkWrite(namespaceId, List.of(
        Map.of("key", "k1", "value", "v1"),
        Map.of("key", "k2", "value", "v2")));
kv.deleteValue(namespaceId, "site");
```

### 5. DNS：通过 SPI 创建 Cloudflare 提供者（ACME DNS-01 场景）

```java
DnsProvider dns = DnsProvider.create("cloudflare")
        .config(DnsConfig.builder()
                .token("cf-api-token")
                .zoneName("example.com")   // 未显式给 zoneId 时，按 zoneName 自动解析
                .build());

dns.addRecord(DnsRecord.builder()
        .type("TXT")
        .name("_acme-challenge.example.com")
        .content("challenge-value")
        .build());

List<DnsRecord> records = dns.listRecords("_acme-challenge.example.com", "TXT");
dns.removeRecord(DnsRecord.builder()
        .type("TXT")
        .name("_acme-challenge.example.com")
        .build());
```

## 配置项

本模块**无 Spring Boot 自动装配，无 `application.yml` / `application.properties` 配置键**
（resources 下仅有 SPI 注册文件）。配置通过 `CloudflareConfig` 以构造方式注入；
如需接入 Spring，`CloudflareConfig` 的 Javadoc 建议由宿主自行用 `@ConfigurationProperties` 绑定。

### `CloudflareConfig`（全部门面与 D1 共用）

| 字段 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `token` | String | 无 | API 令牌，走 Bearer 鉴权；与 `email`+`apiKey` 二选一 |
| `email` | String | 无 | 全局 API Key 对应邮箱，与 `apiKey` 搭配 |
| `apiKey` | String | 无 | 全局 API Key，与 `email` 搭配 |
| `userServiceKey` | String | 无 | 用户服务 Key，仅 Zero Trust 部分端点使用 |
| `accountId` | String | 无 | 账户标识，账户级端点（D1/KV/R2/Workers/Pages/Tunnel）必需 |
| `databaseId` | String | 无 | 默认 D1 数据库标识；未显式传给引擎时必填 |
| `baseUrl` | String | `https://api.cloudflare.com/client/v4` | API 基础地址，Cloudflare 固定 |
| `timeoutMs` | long | `30000` | 单次请求连接与读取超时（毫秒） |
| `maxRetries` | int | `2` | 429/5xx/网络异常的重试次数（不含首次） |
| `retryBackoffMs` | long | `500` | 指数退避基础间隔（毫秒），上限 10 秒 |

### `DnsConfig`（DNS 场景，来自 common-starter 的通用配置）

| 字段 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `token` | String | 无 | Cloudflare API Token |
| `zoneName` | String | 无 | 区域名称（主域名）；未给 `zoneId` 时必填，用于解析 zoneId |
| `zoneId` | String | 无 | 区域 ID，可选；显式给出时跳过按名称解析 |
| `baseUrl` | String | `https://api.cloudflare.com/client/v4` | API 基础地址，可选 |
| `timeoutMs` | long | `30000` | 单次请求超时（毫秒） |

## SPI 扩展点

本模块唯一的 SPI 扩展点是 **DNS 提供者**：

- **契约接口**：`com.chua.common.support.network.dns.DnsProvider`（由 `utils-support-common-starter` 提供，含 `config` / `addRecord` / `removeRecord` / `listRecords` 与静态工厂 `create(name)`）
- **本模块实现**：`com.chua.cloudflare.support.dns.CloudflareDnsProvider`，注解 `@Spi("cloudflare")`
- **注册文件**：`src/main/resources/META-INF/extensions/com.chua.common.support.network.dns.DnsProvider`，内容为：
  ```
  cloudflare=com.chua.cloudflare.support.dns.CloudflareDnsProvider
  ```
- **获取方式**：`DnsProvider.create("cloudflare")`，内部经 `ServiceProvider.of(DnsProvider.class).getNewExtension("cloudflare")` 实例化

实现行为要点（源自码）：

- `config(DnsConfig)`：用 token + baseUrl 构造内部 `CloudflareClient`；优先使用 `DnsConfig.zoneId`，否则以 `GET /zones?name={zoneName}` 解析
- `addRecord(DnsRecord)`：`POST /zones/{zoneId}/dns_records`，写入 `type/name/content/ttl`；`priority` 非空时附带；A/AAAA/CNAME 记录附带 `proxied`
- `removeRecord(DnsRecord)`：先按 `name + type` 调 `listRecords` 匹配，再对每条命中记录 `DELETE /zones/{zoneId}/dns_records/{id}`
- `listRecords(name, type)`：`GET /zones/{zoneId}/dns_records`，可选拼接 `name`、`type` 过滤参数，映射回 `DnsRecord`（含 `id`、`ttl`、`proxied`）

D1 能力（`CloudflareD1Engine` 等）为直接类调用，**不走 SPI**。

## 构建与依赖

在本仓库根目录执行（JDK 25）：

```bash
mvn -o -q compile -DskipTests
```

依赖树（`pom.xml` 实际声明）：

```text
com.chua:utils-support-cloudflare-starter:4.0.0.51
├── com.chua:utils-support-common-starter   （同版本；HTTP 抽象、JSON、SPI、异常、集合包装）
└── org.junit.jupiter:junit-jupiter          （test；版本由根 POM 导入的 BOM 托管）
```

- 父模块：`utils-support-cloud-parent`（聚合于 `utils-support-parent-starter`）
- 本模块不依赖任何 `spring-*` 上层业务 starter，符合「最底层工具库」的依赖方向约束
- 对外暴露的类型均在 `com.chua.cloudflare.support` 及其 `api` / `d1` / `dns` 子包内

## 边界：这些能力不在本模块

| 不提供 | 说明 |
|---|---|
| R2 对象读写 | 门面只覆盖桶管理；对象上传/下载走 R2 的 S3 兼容接口，需要时用独立 R2 SDK |
| Zone 之外的账户级业务编排 | 账户成员、计费、审计等未封装；需要时用通用 `call` 直接调对应 v4 端点 |
| D1 事务语义保证 | `batch` 是否原子执行取决于 D1 服务端行为，本模块不做本地事务补偿 |
| Spring 自动装配 | 无 `AutoConfiguration`、无 `spring.factories`、无配置属性类 |
| 本地 SQL 执行 | 不内嵌 SQLite，所有 SQL 均提交到 Cloudflare D1 服务端 |
| 重试的幂等语义 | 非幂等写请求在 5xx 重试时可能重复执行，调用方需自行保证幂等（如带业务唯一键） |
