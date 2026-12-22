# utils-support-valkey-starter

Valkey 引擎与客户端：Valkey 与 Redis 的 RESP 协议与命令集同源，本模块是 `utils-support-redis-starter` 的**薄子类包装**，只换 SPI 名 `valkey`，不另写第二份命令实现。SPI 别名 `valkey`（`Engine` / `KvEngine` / `CdcEngine`），以及 `valkey-stream`（Redis Streams 事件源）。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-valkey-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-redis-starter`（`RedisClient`、`RediSearchEngine`、`RedisCdcEngine`）；`utils-support-datasource-starter` 仅测试态 `provided`（`@TableName` 推导）。

## 类与入口

| 类 | 父类 | 作用 |
| --- | --- | --- |
| `ValkeyEngine` | `RediSearchEngine` | `Engine` 实现：`store/query/count` 与扫描回退全部复用 Redis 侧 |
| `ValkeyClient` | `RedisClient` | `KvEngine` 实现：同步走 Jedis、响应式走 Lettuce，含 CAS Lua 脚本 |
| `ValkeyCdcEngine` | `RedisCdcEngine` | 键空间 CDC，`kind()` 为 `valkey-keyspace` |
| `ValkeyStreamChangeSource` | `RedisStreamChangeSource` | Redis/Valkey Streams 事件源，`type()` 为 `valkey-stream` |

```java
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.ServiceProvider;

Engine engine = Engine.create("valkey");
KvEngine kv = ServiceProvider.of(KvEngine.class).getExtension("valkey");
```

连接地址按 `RedisClient` 口径传 `redis://host:port`（协议名与 RESP 同源，`valkey://` 亦按主机端口解析）：

```java
try (var client = new com.chua.valkey.support.client.ValkeyClient("redis://192.168.200.200:6381", "<密码>")) {
    client.put("k", "v", java.time.Duration.ofHours(1));
    String v = client.get("k");
}
```

## 能力边界

- 复用的能力：Kv 读写、TTL、`incr`、前缀扫描、CAS（Lua）、响应式 `reactiveSet/reactiveGet`；Engine 的 `store/query/count` 与扫描回退；键空间 CDC；Redis Streams 事件源（XREAD / 消费组 ACK，真实 Valkey Streams 未实测）。
- 未实现：分表规则（`supportsSharding()=false`，`registerShardRule` 抛 `UnsupportedOperationException`，消息含「不支持」）。
- RediSearch 原生查询能力取决于服务端是否加载对应模块；与 Redis 侧同一口径，本模块不额外开启。
- 新增命令只能在 Redis 侧加，不要在 valkey 侧复制一份（同一能力两份实现 = S0）。

## SPI 注册

```
META-INF/extensions/com.chua.common.support.lang.datasource.engine.Engine        valkey=com.chua.valkey.support.engine.ValkeyEngine
META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine          valkey=com.chua.valkey.support.client.ValkeyClient
META-INF/extensions/com.chua.common.support.lang.datasource.engine.cdc.CdcEngine valkey=com.chua.valkey.support.engine.ValkeyCdcEngine
META-INF/extensions/com.chua.common.support.stream.change.StreamChangeSource        valkey-stream=com.chua.valkey.support.stream.ValkeyStreamChangeSource
```

## 验证

- `ValkeyPortalTest`（3 例，无需服务端）：`Engine.create("valkey")` 得到 `ValkeyEngine`、`KvEngine` 门户得到 `ValkeyClient`、构造器不发起连接、分表被拒。
- `ValkeyRealProbeTest`（4 例，真实链路，需 `-Dengine.probe.valkey.url=redis://host:port`）：KV 往返/TTL/前缀扫描、CAS 与 KEEPTTL、Lettuce 响应式往返、Engine `store/query/count`；未给连接串时整类跳过，不误报通过。默认探针目标为 `192.168.200.200:6381`。

```bash
mvn -o test -pl utils-support-middleware-parent/utils-support-valkey-starter -Dmaven.test.skip=false -DskipTests=false -Dtest=ValkeyPortalTest
```

## 边界

- 不含 Valkey 集群拓扑管理、ACL 管理或服务端模块加载。
- 真实链路依赖外部 Valkey 实例，本模块不内嵌服务端。

## 构建

```bash
mvn -o -pl utils-support-middleware-parent/utils-support-valkey-starter -am compile -DskipTests
```

返回 [中间件分组](../README.md)。
