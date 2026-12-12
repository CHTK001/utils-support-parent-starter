# utils-support-support-starter

认证对象分片分发底座：服务端按清单与分片下发源码，客户端验签、重组后经 `ScriptMarker` 创建完整对象，并支持定时拉取与版本热替换。本模块是纯 Java 底层，不依赖 Spring；Spring 装配在 `spring-support-support-starter`。

版本 `4.0.0.51`，JDK 25，包名 `com.chua.support.support`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-support-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

生产依赖只有 `utils-support-common-starter` 与 `slf4j-api`。动态源码要真的编译成对象，宿主还须在 classpath 提供 `ScriptMarker` 实现（例如 `utils-support-asm-starter` 的 `dynamic`，或 Groovy/Java 标记器）；本模块不内置标记器实现。

## 协议

一次拉取分两段：先清单，后分片。

```text
客户端 knownVersion ──OP_MANIFEST──▶ 服务端
服务端                        ◀──NOT_CHANGED / 清单（含签名）
客户端验清单签名、年龄、源码上限、整源哈希预期
客户端逐片 ──OP_FRAGMENT(index)──▶ 服务端
服务端                     ◀──分片字节 + 分片 SHA-256
客户端按 index 填入对应偏移 → 校验整源 SHA-256 → UTF-8 解码
客户端 ScriptMarker.createObject(source, args...) → 原子换入 Holder
```

帧为大端二进制，格式前缀 `FORMAT_VERSION=1`。请求绑定 `op/objectId/knownVersion/index` 的 SHA-256 到 HMAC；响应按操作分开解码清单或分片，未知状态、缺正文、尾随字节、超大文本/分片均拒绝。

| 契约 | 位置 | 说明 |
| --- | --- | --- |
| `SupportManifest` | `protocol` | 版本、源码长度、分片数/大小、整源 SHA-256、签发时间、清单 HMAC；构造时自洽校验 |
| `SupportFragment` | `protocol` | 单片字节与 SHA-256；构造时校验哈希，访问器返回副本 |
| `SupportAuth` | `protocol` | `appKey + timestamp + nonce + HMAC`；服务端按时间窗与 nonce 去重验签 |
| `SupportFrame` | `protocol` | 请求/响应编解码，清单与分片严格分型 |
| `SupportPayloadStore` | `spi` | 服务端数据源契约；内存实现为单机兜底，其他存储由宿主注入 |
| `SupportAuthenticator` | `spi` | 身份认证契约；默认 `AppKeySupportAuthenticator`，后续 OAuth 实现替换本契约而不改协议 |
| `SupportUpdateListener` | `spi` | 更新、未变更、失败三路回调；失败时旧对象保持服务 |

## 服务端

内存存储每次 `publish` 生成递增版本，版本分配与整代替换在同一临界区，避免并发发布逆序覆盖；空源码拒绝发布。

```java
SupportKeyPairs.KeyPair pair = SupportKeyPairs.generate();
InMemorySupportPayloadStore store = new InMemorySupportPayloadStore();
store.publish("demo.object", "public class Demo { public String value() { return \"ok\"; } }", 8192);

ServerSetting setting = ServerSetting.defaults();
setting.setHost("127.0.0.1");
setting.setPort(18080);
setting.setEncrypt(true);
setting.setEncryptType("keylog");
setting.setEncryptKey(pair.serverKey());

JdkTcpServer server = SupportTcpServerFactory.createAndStart(
        setting, store,
        new AppKeySupportAuthenticator(Map.of("demo-app", "shared-secret")),
        "manifest-sign-secret");
```

服务端清单签发密钥与客户端 appkey 共享密钥是两把独立密钥：前者证明“清单是谁发的”，后者证明“请求是谁发的”。

## 客户端

对象由客户端本地登记：`objectId`、Marker 名、构造参数一次性定死，服务端只按 `objectId` 返回源码。定时拉取单飞执行；版本未变不拉分片、不重编译；拉取、分片、验签、编译任一步失败都不替换当前对象。

```java
JdkTcpClient transport = new JdkTcpClient().encrypt("keylog", pair.clientKey());
SupportObjectClient client = new SupportObjectClient(
        transport, "127.0.0.1", server.getPort(),
        "demo-app", "shared-secret", "manifest-sign-secret");
client.register(new SupportObjectClient.Registration("demo.object", "dynamic", new Object[0]));
client.addListener(new SupportUpdateListener() {
    @Override public void onUpdated(String objectId, long version, Object instance) { /* 新对象已换入 */ }
    @Override public void onFailed(String objectId, long version, Throwable error) { /* 旧对象仍服务 */ }
});
client.start(5_000, 500);
Object current = client.get("demo.object");
```

客户端默认拒绝超过 5 分钟未签发的清单，以及超过 8 MiB 的源码；完整绑定串应使用 `client:<公钥>#<指纹>`，服务端公钥被替换时在传输层直接拒绝。

## 安全边界

- 传输机密性复用 common 的 keylog 流式加密：长期 X25519 公私钥 + 每连接/每帧临时 ECDH + HKDF + AES-GCM；本模块不另造密码原语。
- 身份与传输分离：keylog 公钥不是身份，appkey HMAC、时间窗、nonce 去重独立校验；未来 OAuth 协议实现同一 `SupportAuthenticator` 契约。
- 清单 HMAC 绑定版本、长度、分片布局、整源哈希和签发时间；分片与整源均有 SHA-256，任一不一致 fail-closed。
- 源码会在客户端 JVM 内编译执行：只有能被服务端签名链信任的发布源才可写入 `SupportPayloadStore`。

## 构建与测试

```bash
mvn -o test -f utils-support-core-parent/utils-support-support-starter/pom.xml '-Dmaven.test.skip=false' '-DskipTests=false'
```

门户测试 `SupportObjectPortalTest` 走真实回环 TCP 与 keylog：首次建对象、同版不重编译、升版替换、未认证拒绝、清单验签拒绝、定时拉取、清单/认证契约、尾随帧拒绝。无 `dynamic` 标记器时整组跳过，不伪造通过。
