模块：utils-support-s3-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-s3-starter｜构建：pom.xml｜最后更新：2026-12-21

## 1. 模块说明

- 一句话定位：S3 对象存储集成模块（官方 AWS SDK for Java S3，路径风格访问兼容 S3 协议端点），供需要对象存储的宿主按 SPI 名 `s3` 取用。
- 依赖方向：上游依赖 `utils-support-common-starter`（FileStorage SPI 契约与存储抽象）、`com.amazonaws:aws-java-sdk-s3`（版本由根 POM dependencyManagement 单源托管）；下游为按需装配的宿主。
- 边界：归属本模块的仅是 S3 客户端实现；存储契约、门面与其它存储实现（minio 等）不归本模块。
- 装配入口：SPI 索引自动发现（`@Spi("s3")`，同包扫描）。
- 协作契约（与相邻模块）：实现 `FileStorage` SPI（经 `AbstractFileStorage`），别名 `s3`；与 `utils-support-minio-starter` 独立共存，各注册各的 SPI 名。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| S3 对象存储（Put/Get/List/Exist/Delete） | 支持 | `com.chua.s3.support.storage.S3FileStorage`（本模块唯一实现类）；`mvn -o compile` 通过（2026-12-14） |
| 对象变化监听（FileStorage 快照轮询） | 支持（真实 S3 兼容服务未实测；漏掉两次轮询间短命对象） | `S3ObjectChangeSource` 复用 common 快照差异实现；真实端点未测 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.storage.FileStorage | s3 | com.chua.s3.support.storage.S3FileStorage | utils-support-s3-starter | 支持 | `META-INF/extensions/com.chua.common.support.storage.FileStorage` 登记实现类全名；真实 S3 端点读写未实测 |
| com.chua.common.support.storage.change.ObjectChangeSource | s3 | com.chua.s3.support.storage.S3ObjectChangeSource | utils-support-s3-starter | 支持（轮询；S3 真实服务未实测） | `META-INF/extensions/com.chua.common.support.storage.change.ObjectChangeSource`；继承 common 快照轮询器，构造时创建并拥有 S3FileStorage |

## 4. 任务：已完成

- ~~接入 S3 ObjectChangeSource~~（2026-12-21，证据：`S3ObjectChangeSource` + SPI 索引；`S3ObjectChangeSourcePortalTest` 1/1；真实 S3 兼容服务未实测）

- ~~按能力族归位父模块：middleware → filesystem（对象存储归 FileStorage 族）~~（2026-12-17，证据：`mvn -o compile` EXIT=0、父 POM validate EXIT=0）

- ~~README 建设：补齐 FileStorage SPI 索引（原缺失，`createStorage("s3")` 恒 null）并按源码说明能力~~（2026-12-15，证据：新增 `META-INF/extensions/com.chua.common.support.storage.FileStorage`；探针 `EXTENSIONS=[S3]`/`INSTANCE=com.chua.s3.support.storage.S3FileStorage`/`PROBE_OK`；编译 EXIT=0；真实端点读写未实测；编码 BOM=0/FFFD=0）

- ~~恢复模块 POM 并通过编译与安装~~（2026-12-14，证据：`mvn -o -f utils-support-s3-starter/pom.xml install` BUILD SUCCESS，坐标 `com.chua:utils-support-s3-starter:4.0.0.51` 已入 `D:/maven-repo`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- S3 `FileStorage` SPI 真实端点读写未实测（FileStorage 与 ObjectChangeSource 的 SPI 索引均已登记；需可连接 S3 兼容服务后实测）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`S3FileStorage`（`@Spi("s3")`）
- 对象变更是通用 FileStorage 分页快照差异；无 S3 原生通知队列、版本位点或服务端续读，本轮真实兼容端点未验证。
- 当前有效口径：版本单源（aws-java-sdk-s3 由根 POM DM 托管，当前 1.12.797）；与 minio 实现完全独立不混用
- 易踩坑：SPI 索引缺失时注册不保证可达，需补索引后以 `ServiceProvider.of(FileStorage.class).getExtension("s3")` 真实取用作判据，不能只看编译绿
- 最近一次大任务结论：2026-12-14 恢复 POM（此前仅源码入库、无 pom 致 reactor 解析失败），编译与安装通过；真连端点未实测
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
