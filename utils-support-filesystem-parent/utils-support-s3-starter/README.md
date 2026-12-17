# utils-support-s3-starter

S3 对象存储实现：基于官方 AWS SDK for Java S3（`com.amazonaws:aws-java-sdk-s3`），以路径风格访问兼容全部 S3 协议端点（Backblaze B2、Ceph、自建 S3 等）。SPI 别名 `s3`。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-s3-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖 `utils-support-common-starter`（`FileStorage` 契约与 `ServiceProvider`）与 `com.amazonaws:aws-java-sdk-s3`（版本由根 POM `dependencyManagement` 单源托管）。

与 `utils-support-minio-starter` 完全独立：两者都实现 `FileStorage`，但只注册各自的 SPI 名（`minio` / `s3`），互不依赖。

## 使用

```java
import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.setting.BucketSetting;

BucketSetting setting = BucketSetting.builder()
        .endpoint("https://s3.us-east-005.backblazeb2.com")
        .bucket("driverdef")
        .accessKeyId("<Application Key ID>")
        .accessKeySecret("<Application Key>")
        .build();

FileStorage storage = FileStorage.createStorage("s3", setting);
```

`endpoint` 必填且必须带协议头：客户端用 `withEndpointConfiguration` + `withPathStyleAccessEnabled(true)` 构建，与 `withRegion` 互斥。`region` 未配置时签名区域回落 `us-east-1`（B2 等兼容端点的签名区域口径），不影响请求地址。

## 能力

| 方法 | 实现要点 |
| --- | --- |
| `putObject` | `file` 走流式上传（不把整文件读进内存）、`inputStream` 直传、`content` 走字节数组；`metadata.contentType` 透传；返回 `endpoint/bucket/key` 拼接地址 |
| `getObject(GetObjectRequest)` | `offset/length` 转 S3 Range 下推；返回流与 `size/contentType/lastModified/etag`；失败路径关闭已打开的对象流 |
| `getObject(key)` | 按最后一个 `/` 拆成文件名与目录后委托上一个方法 |
| `deleteObject` | `deleteObject`，异常转 `FAILURE` |
| `existObject` | 用 `getObjectMetadata`（HEAD）判定：仅 404 视为不存在，403 与其它服务端错误一律 `FAILURE`（不用 `doesObjectExist`，它把无权限也当不存在） |
| `listObject` | `listObjectsV2`，`limit` 夹到 1~1000，`marker` 作 `continuationToken`，截断时回填下一页令牌 |
| `supportsRange` | 返回 `true` |
| `createMultipartStorage` | 继承 `AbstractFileStorage` 的本地临时目录实现，`close()` 时清理未完成分片 |

本模块不实现 `TransferManager` 原生分段上传，也没有断点续传元数据。

## SPI 注册

`FileStorage` 契约不在同包，必须登记索引：

```
src/main/resources/META-INF/extensions/com.chua.common.support.storage.FileStorage
com.chua.s3.support.storage.S3FileStorage
```

类上同时标 `@Spi("s3")`。缺索引时 `FileStorage.createStorage("s3", ...)` 返回 null，而编译与类加载都不会报错。

## 验证

- 注册与实例化探针（本地，无网络）：`EXTENSIONS=[S3]`、`FileStorage.createStorage("s3", ...)` 得到 `com.chua.s3.support.storage.S3FileStorage`，输出 `PROBE_OK`。
- 真实端点读写（上传/下载/Range/列表/删除）**未实测**：需要 B2/Ceph/自建 S3 的凭据与桶。

## 边界

- 只做对象读写、Range、列表与删除；桶策略、生命周期、静态网站等管理面不在本模块。
- 不承诺断点续传与多段并行上传。
- `listObject` 的 `limit` 越界会被静默夹取，不报错。

## 构建

```bash
mvn -o -pl utils-support-filesystem-parent/utils-support-s3-starter -am compile -DskipTests
```

返回 [中间件分组](../README.md)。
