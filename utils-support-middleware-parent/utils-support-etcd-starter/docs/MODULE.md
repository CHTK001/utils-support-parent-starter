模块：utils-support-etcd-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-etcd-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：提供 etcd v3 revision watch 到 common `PolledDirectory` 的适配，供需要监听指定 KV 前缀的调用方使用。
- 依赖方向：上游依赖 common `PolledDirectory` / SPI 契约与 jetcd-core；下游由 `ServiceProvider` 使用方按 endpoint/prefix 创建。
- 边界：归属 etcd key 前缀 watch 与 revision 续读；不归属数据库行级 CDC、etcd 集群部署管理或配置中心全量枚举。
- 装配入口：`META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory`，别名 `etcd`。
- 协作契约：实例构造参数为 endpoint、prefix；监听器注册后调用 `start`，`currentPosition` 回读 revision，`seedPosition` 预置 revision。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 指定 prefix 的 etcd v3 watch | 支持（etcd 3.5.18 真实单节点验收） | `EtcdPolledDirectory`；watch 按 prefix 和 revision 建立；真实端点 PUT/UPDATE/DELETE 通知均通过 |
| revision 续读与 CREATE/MODIFY/DELETE 映射 | 支持（真实服务端已测） | 快照 header revision + 1 启动 watch；真实测试连续两轮均验证 PUT→CREATE、再次 PUT→MODIFY、DELETE→DELETE，停止后用 currentPosition 新实例续读并只收到后续 PUT |
| 行级 before/after CDC | 不支持 | etcd KV watch 只提供 key/value 版本事件，不含关系表/行主键语义 |
| compaction 后自动补读 | 不支持（错误可见） | 真实 etcd 3.5.18 单节点探针 `ETCD_COMPACTION_ERROR_PASS revision=2 compact=4 error=CompactedException`；旧 revision 触发 `onError(OVERFLOW, ...)`，不静默跳到最新 revision |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.directory.PolledDirectory | etcd | com.chua.etcd.support.directory.EtcdPolledDirectory | utils-support-etcd-starter | 支持（etcd 3.5.18 真实单节点已测） | SPI 索引 + `@Spi("etcd")`；`EtcdPolledDirectoryPortalTest` 3/3，含 PUT/UPDATE/DELETE、revision 续读与 compaction error |

## 4. 任务：已完成

- ~~新增 etcd revision PolledDirectory SPI~~（2026-12-22，证据：leaf compile BUILD SUCCESS；`EtcdPolledDirectoryPortalTest` 3/3（含真实端点）；middleware parent/root validate BUILD SUCCESS；编码 11 文件 BOM=0/NOT_UTF8=0/U+FFFD=0）

## 5. 任务：进行中


## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- `EtcdPolledDirectory` 先读取 prefix 快照，再从 `header.revision + 1` 建 watch，避免 snapshot/watch 间隙漏事件；显式 seed 是最后已处理 revision，恢复从 `seed + 1` 开始，避免重复该 revision。
- 配置属性 `username` / `password` 可选；endpoint 与 prefix 必须通过 SPI 构造参数显式提供。
- etcd watch 自带 revision 重放，但服务端 compaction 会让旧 revision 不可恢复；发生 watch 错误时上报错误，不静默重置位点。
- 真实验证使用官方 GitHub release 的 `etcd-v3.5.18-windows-amd64.zip`，SHA256 与同版 `SHA256SUMS` 一致；临时单节点只监听 `127.0.0.1:12379/12380`，用后按 PID 停止并删除数据目录。`EtcdPolledDirectoryPortalTest` 连续两轮 `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`，覆盖 API snapshot/watch、PUT/UPDATE/DELETE、key/value、revision 续读、关闭后端口释放；一次性 compaction 探针通过 `ETCD_COMPACTION_ERROR_PASS`。
