模块：utils-support-zip4j-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-zip4j-starter｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

- 一句话定位：给 `Extractor` SPI 补一个**带密码 ZIP 解压**实现（ZipCrypto / WinZip AES），供 AI 训练数据、知识库/Agent 包、tshark 工件包等「用户上传的压缩包」场景使用。
- 依赖方向：上游 `utils-support-common-starter`（`Extractor` 契约 + `ExtractorFactory` 门户）、`net.lingala.zip4j:zip4j`；下游：需要密码解压的宿主（本仓暂无硬依赖，按需引入）。
- 边界：本模块只做 ZIP 解压这一件事。普通 ZIP 解压归 `utils-support-common-starter` 的 `ZipExtractor`（JDK `java.util.zip`，零三方依赖）；ZIP **打包/加密写入**归 `utils-support-filesystem-starter` 的 `Zip4jFileSystem`（`FileSystem` SPI）；tar/tar.gz/gz 归 common 的其它 `Extractor`。不得在本模块重复实现上述能力（R4）。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.network.download.extractor.Extractor`，登记 `zip=com.chua.zip4j.support.extractor.Zip4jExtractor`；`@Spi(value = "zip", order = 100)`。
- 协作契约：实现 `com.chua.common.support.network.download.extractor.Extractor`；**与 common 的 JDK 实现同名（`zip`）覆盖**——`ServiceProvider` 在同一别名下按 order 降序取第一个（本模块 100 > common 0），所以引入即覆盖、未引入自动回落，调用方代码零改动，也不需要额外记第二个别名。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 普通 ZIP 解压（含目录条目、嵌套路径） | 支持 | `Zip4jExtractorTest#plainZipExtractsNestedEntriesByContent`（真实 `ZipOutputStream` 产物逐字节回读） |
| 带密码 ZIP 解压（ZipCrypto / WinZip AES） | 支持 | `Zip4jExtractorTest#encryptedZipRequiresPassword`（真实 zip4j 加密包 + 正确口令解压） |
| 加密包未给口令时拒绝（不产出半解压结果） | 支持 | 同上用例：无口令 `extract` 返回 `false` |
| Zip Slip 越界整体拒绝 | 支持 | `Zip4jExtractorTest#zipSlipIsRejectedBeforeAnyExtraction` |
| 错误口令 / 非 ZIP 内容 / 超 5000 条 | 支持（失败返回 false） | `Zip4jExtractorTest#wrongPasswordIsRejected`、`#corruptZipReturnsFalseWithoutThrow`、`#entryCountAboveLimitIsRejected` |
| WinZip AES-256 加密包解压 | 支持 | `Zip4jExtractorTest#aesEncryptedZipExtractsWithPassword` |
| 条目数上限（防 zip 炸弹，5000 条） | 支持 | `Zip4jExtractor.MAX_ENTRIES` + 解压前拦截（与 common JDK 实现同口径，未单列用例） |
| 分卷 ZIP（`.z01` + `.zip`）解压 | 支持 | `Zip4jExtractorTest#splitArchiveExtractsByContent`（200 KB STORE 包按 64 KB 分片，逐字节回读） |
| 作为 `.zip` 的首选实现（工厂优先级） | 支持 | `Zip4jExtractorTest#factoryPrefersZip4jImplementationForZipFiles`（断言命中 `Zip4jExtractor`） |
| ZIP 打包/加密写入 | 不支持 | 不属本模块：归 `utils-support-filesystem-starter` 的 `Zip4jFileSystem` |
| 7z / rar / tar 等其它归档格式 | 不支持 | 不属本模块：tar/tar.gz/gz 归 common 的 `Extractor` 实现，rar/7z 未提供实现（`ExtractorFactory.getExtractor("x.rar")` 返回 null） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.download.extractor.Extractor | zip | com.chua.zip4j.support.extractor.Zip4jExtractor | utils-support-zip4j-starter | 支持 | `META-INF/extensions/com.chua.common.support.network.download.extractor.Extractor` 登记；`@Spi(value="zip", order=100)`，同名覆盖 common 的 zip 实现（order 0） |
| com.chua.common.support.network.download.extractor.Extractor | zip | com.chua.common.support.network.download.extractor.ZipExtractor | utils-support-common-starter | 支持（消费/兜底） | 同一个别名 `zip` 下的 JDK 实现（order 0）；本模块在类路径上时被 order 高的本实现覆盖，`getExtensions()` 里 ZIP 只出现一次（指向本实现） |
| com.chua.common.support.network.download.extractor.Extractor | tar / tar.gz / tgz / gz | TarExtractor / TarGzExtractor / GZipExtractor | utils-support-common-starter | 支持（消费） | `ExtractorFactory#getExtractor` 按扩展名分发，与本模块无耦合 |

## 4. 任务：已完成

- ~~拆分 zip4j 解压实现：common 的 `ZipExtractor` 改回纯 JDK，带密码能力独立成 `utils-support-zip4j-starter`（SPI 名 `zip`、order 100 同名覆盖）~~（2026-12-17，证据：common `ExtractorTest` 20/20、本模块 `Zip4jExtractorTest` 12/12（同别名覆盖 / 优先级 / 普通包 / Zip Slip / 无口令 / 错误口令且目标目录零残留 / AES-256 / 5001 拒绝与正好 5000 允许 / 坏包 / Unicode 条目 / 分卷 `.z01`）、链路探针 14/14 + 12/12）
- ~~SPI 别名收敛：`zip4j` 改为 `zip`，与 common 的 JDK 实现同名，靠 `order = 100 > 0` 覆盖~~（2026-12-18，证据：`Zip4jExtractorTest#sameAliasOverridesJdkImplementation` 断言 `getExtension("zip")` 返回 `Zip4jExtractor` 且注册表里没有 `ZIP4J` 名字）
- ~~新增模块登记：`utils-support-filesystem-parent` 的 `<modules>`、根 POM `dependencyManagement`、根 README 索引与计数、filesystem-parent README 表格~~（2026-12-17，证据：同批文件修改）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 需要密码解压的真实业务调用方尚未接本模块：`Extractor` 契约只有两参 `extract(File, File)`，带口令的 `Zip4jExtractor#extract(File, File, String)` 目前没有调用点（AI 训练数据 / 知识库导入 / tshark 工件包都只能解普通 ZIP）。要开放口令能力需先在契约层加口令参数或门户方法，再改调用方。

## 7. 上下文说明（大任务后必更新）

- **为什么不是「common 直接带 zip4j」**：common 被 200+ 模块传递依赖，历史上它曾把 zip4j 当唯一 `zip` 实现（`520ef5802` 从 filesystem 下沉），等于让所有宿主都背上一个压缩库。现定版：common 只用 JDK 解普通 ZIP，加密 ZIP 作为**可选能力**由本模块提供，谁需要谁引入。
- **同名覆盖而不是另起别名（2026-12-18 定版）**：common 登记 `zip=...ZipExtractor`（`@Spi(order = 0)`），本模块登记 `zip=...Zip4jExtractor`（`@Spi(order = 100)`）。`ServiceProvider#getExtension(name)` 在同一别名下按 order 降序取第一个（`ServiceDefinitionFinder` 用 `COMPARATOR` 选 order 最大的定义），`ExtractorFactory#getExtractor` 遍历 `collect()` 同理，所以**引入本模块即覆盖默认实现、未引入回落 JDK 实现**；`getExtensions()` 里 `ZIP` 只出现一次（指向覆盖者），不产生 `ZIP4J` 这种第二名字，调用方不需要判断实现来源。
- **改优先级 = 改 order**：把本实现 order 调到 0 以下就退回 JDK 实现（普通 ZIP 仍能解、加密 ZIP 变「不支持」）。断言 `Zip4jExtractorTest#sameAliasOverridesJdkImplementation` 与 `#factoryPrefersZip4jImplementationForZipFiles`。
- 运行期 `zip4j` 版本由根 POM `dependencyManagement` 单源管理（当前 2.11.6），子模块不写 inline 版本。
