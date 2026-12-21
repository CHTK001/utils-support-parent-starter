# utils-support-common-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 2306 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Service["Service · 13"]
  L_Mapper["Mapper · 2"]
  L_Entity["Entity · 1"]
  L_Configuration["Configuration · 1"]
  L_Filter["Filter · 37"]
  L_Interceptor["Interceptor · 7"]
  L_Endpoint["Endpoint · 2"]
  L_Provider["Provider · 126"]
  L_Client["Client · 65"]
  L_Application["Application · 1"]
  L_Service -.-> L_Mapper
  L_Mapper -.-> L_Entity
  L_Entity -.-> L_Configuration
  L_Configuration -.-> L_Filter
  L_Filter -.-> L_Interceptor
  L_Interceptor -.-> L_Endpoint
  L_Endpoint -.-> L_Provider
  L_Provider -.-> L_Client
  L_Client -.-> L_Application
```

| 层 | 文件数 |
| --- | --- |
| Service | 13 |
| Mapper | 2 |
| Entity | 1 |
| Configuration | 1 |
| Filter | 37 |
| Interceptor | 7 |
| Endpoint | 2 |
| Provider | 126 |
| Client | 65 |
| Application | 1 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_common_support_network["com.chua.common.support.network · 436"]
  P_com_chua_common_support_lang["com.chua.common.support.lang · 421"]
  P_com_chua_common_support_ai["com.chua.common.support.ai · 345"]
  P_com_chua_common_support_task["com.chua.common.support.task · 203"]
  P_com_chua_common_support_concurrent["com.chua.common.support.concurrent · 137"]
  P_com_chua_common_support_objects["com.chua.common.support.objects · 80"]
  P_com_chua_common_support_converter["com.chua.common.support.converter · 52"]
  P_com_chua_common_support_file["com.chua.common.support.file · 51"]
  P_com_chua_common_support_scatter["com.chua.common.support.scatter · 45"]
  P_com_chua_common_support_utils["com.chua.common.support.utils · 45"]
  P_com_chua_common_support_collection["com.chua.common.support.collection · 43"]
  P_com_chua_common_support_config["com.chua.common.support.config · 33"]
```

## 3. 入口与使用流程


| 控制器 | 基础路径 | 路由数 | 文件 |
| --- | --- | --- | --- |
| AnnotationDefinition | `/` | 0 | utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/reflect/AnnotationDefinition.java |
| AnnotationDefinitionUtils | `/` | 0 | utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/reflect/AnnotationDefinitionUtils.java |

**自动配置登记**（`META-INF/spring/...AutoConfiguration.imports`）：


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.ai.chat.ChatClient` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.chat.ChatClient |
| extensions | `com.chua.common.support.ai.chat.ToolOutputImageHandler` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.chat.ToolOutputImageHandler |
| extensions | `com.chua.common.support.ai.embedding.EmbeddingClient` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient |
| extensions | `com.chua.common.support.ai.image.AiImageDetector` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.image.AiImageDetector |
| extensions | `com.chua.common.support.ai.rag.RagClient` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.rag.RagClient |
| extensions | `com.chua.common.support.ai.rag.RagClient$UploadProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.rag.RagClient$UploadProvider |
| extensions | `com.chua.common.support.ai.rule.RuleBuilder` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.rule.RuleBuilder |
| extensions | `com.chua.common.support.ai.splitter.TextSplitterProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.ai.splitter.TextSplitterProvider |
| extensions | `com.chua.common.support.browser.BrowserEngine` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.browser.BrowserEngine |
| extensions | `com.chua.common.support.codec.Decoder` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.codec.Decoder |
| extensions | `com.chua.common.support.concurrent.collapse.CollapseExecutorFactory` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.collapse.CollapseExecutorFactory |
| extensions | `com.chua.common.support.concurrent.lock.LockProvider` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.lock.LockProvider |
| extensions | `com.chua.common.support.concurrent.offset.OffsetStore` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.offset.OffsetStore |
| extensions | `com.chua.common.support.concurrent.threadflow.CpuAffinityProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.threadflow.CpuAffinityProvider |
| extensions | `com.chua.common.support.concurrent.threadflow.ThreadScopeProvider` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.concurrent.threadflow.ThreadScopeProvider |
| extensions | `com.chua.common.support.config.loader.ConfigSaveOrLoader` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.config.loader.ConfigSaveOrLoader |
| extensions | `com.chua.common.support.datasource.join.JoinStrategy` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.datasource.join.JoinStrategy |
| extensions | `com.chua.common.support.document.DocumentProvider` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.document.DocumentProvider |
| extensions | `com.chua.common.support.export.spi.MetaResolver` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.export.spi.MetaResolver |
| extensions | `com.chua.common.support.file.FileSystem` | 7 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.file.FileSystem |
| extensions | `com.chua.common.support.lang.algorithm.cipher.AesSymmetricCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.AesSymmetricCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.BlowfishSymmetricCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.BlowfishSymmetricCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.ChaCha20Poly1305SymmetricCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.ChaCha20Poly1305SymmetricCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.ChaCha20SymmetricCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.ChaCha20SymmetricCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.DesSymmetricCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.DesSymmetricCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.EcdsaSignatureCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.EcdsaSignatureCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.Ed25519SignatureCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Ed25519SignatureCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.Ed448SignatureCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Ed448SignatureCipher |
| extensions | `com.chua.common.support.lang.algorithm.cipher.Pbkdf2KeyDeriver` | 5 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.Pbkdf2KeyDeriver |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PemPrivateKeyConverter` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PemPrivateKeyConverter |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PemPublicKeyConverter` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PemPublicKeyConverter |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PrivateKeyDeriver` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PrivateKeyDeriver |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PrivateKeyExporter` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PrivateKeyExporter |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PrivateKeyImporter` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PrivateKeyImporter |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PublicKeyDeriver |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PublicKeyExporter` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PublicKeyExporter |
| extensions | `com.chua.common.support.lang.algorithm.cipher.PublicKeyImporter` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.PublicKeyImporter |
| extensions | `com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.cipher.RsaAsymmetricCipher |
| extensions | `com.chua.common.support.lang.algorithm.crypto.Codec` | 8 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.crypto.Codec |
| extensions | `com.chua.common.support.lang.algorithm.crypto.StreamCodec` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.algorithm.crypto.StreamCodec |
| extensions | `com.chua.common.support.lang.ast.ExpressionParser` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.ast.ExpressionParser |
| extensions | `com.chua.common.support.lang.benchmark.Benchmark` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.benchmark.Benchmark |
| extensions | `com.chua.common.support.lang.cmd.CliTool` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.cmd.CliTool |
| extensions | `com.chua.common.support.lang.datasource.flyway.Flyway` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.flyway.Flyway |
| extensions | `com.chua.common.support.lang.datasource.flyway.ScriptConverter` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.flyway.ScriptConverter |
| extensions | `com.chua.common.support.lang.datasource.series.SeriesEngine` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.datasource.series.SeriesEngine |
| extensions | `com.chua.common.support.lang.directory.PolledDirectory` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory |
| extensions | `com.chua.common.support.lang.document.DocumentProvider` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.document.DocumentProvider |
| extensions | `com.chua.common.support.lang.document.OpenApiDocumentProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.document.OpenApiDocumentProvider |
| extensions | `com.chua.common.support.lang.placeholder.PlaceholderResolver` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.placeholder.PlaceholderResolver |
| extensions | `com.chua.common.support.lang.script.marker.ScriptMarker` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.script.marker.ScriptMarker |
| extensions | `com.chua.common.support.lang.view.ViewParser` | 9 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.view.ViewParser |
| extensions | `com.chua.common.support.mock.MockString` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.mock.MockString |
| extensions | `com.chua.common.support.network.accelerate.UrlAccelerator` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.accelerate.UrlAccelerator |
| extensions | `com.chua.common.support.network.annotations.ListenerParser` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.annotations.ListenerParser |
| extensions | `com.chua.common.support.network.client.spi.HttpClientExecutor` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.client.spi.HttpClientExecutor |
| extensions | `com.chua.common.support.network.discovery.ServiceDiscovery` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery |
| extensions | `com.chua.common.support.network.dns.DnsResolverProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.dns.DnsResolverProvider |
| extensions | `com.chua.common.support.network.dns.DnsServerProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.dns.DnsServerProvider |
| extensions | `com.chua.common.support.network.download.DownloadService` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.download.DownloadService |
| extensions | `com.chua.common.support.network.download.extractor.Extractor` | 9 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.download.extractor.Extractor |
| extensions | `com.chua.common.support.network.ip.IpPosition` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.ip.IpPosition |
| extensions | `com.chua.common.support.network.ip.pool.IpCollector` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.ip.pool.IpCollector |
| extensions | `com.chua.common.support.network.rpc.RpcClient` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.rpc.RpcClient |
| extensions | `com.chua.common.support.network.rpc.RpcServer` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.rpc.RpcServer |
| extensions | `com.chua.common.support.network.server.filter.rate.RateLimitProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.filter.rate.RateLimitProvider |
| extensions | `com.chua.common.support.network.server.filter.ServerFilter` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter |
| extensions | `com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser |
| extensions | `com.chua.common.support.network.server.resolver.HandlerMethodArgumentResolver` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.resolver.HandlerMethodArgumentResolver |
| extensions | `com.chua.common.support.network.server.Server` | 7 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.Server |
| extensions | `com.chua.common.support.network.server.SyncServer` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.SyncServer |
| extensions | `com.chua.common.support.network.server.transfer.TransferConnector` | 6 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.transfer.TransferConnector |
| extensions | `com.chua.common.support.network.sip.SipStreamCompressor` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.sip.SipStreamCompressor |
| extensions | `com.chua.common.support.network.sync.SyncClient` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.sync.SyncClient |
| extensions | `com.chua.common.support.objects.creator.Quick` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.creator.Quick |
| extensions | `com.chua.common.support.objects.environment.ConfigValueExpressionResolver` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.environment.ConfigValueExpressionResolver |
| extensions | `com.chua.common.support.objects.inject.BeanDefinitionConfigInjector` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionConfigInjector |
| extensions | `com.chua.common.support.objects.inject.BeanDefinitionMethodInjector` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionMethodInjector |
| extensions | `com.chua.common.support.objects.inject.BeanDefinitionServiceInjector` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionServiceInjector |
| extensions | `com.chua.common.support.objects.register.BeanDefinitionRegister` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.register.BeanDefinitionRegister |
| extensions | `com.chua.common.support.objects.resolver.BeanConstructorResolver` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.resolver.BeanConstructorResolver |
| extensions | `com.chua.common.support.scatter.discovery.ScatterDiscoveryProvider` | 3 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.scatter.discovery.ScatterDiscoveryProvider |
| extensions | `com.chua.common.support.scatter.node.ScatterNodeServerProvider` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.scatter.node.ScatterNodeServerProvider |
| extensions | `com.chua.common.support.scatter.ScatterRemoteClient` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.scatter.ScatterRemoteClient |
| extensions | `com.chua.common.support.scatter.transport.ScatterFrameTransport` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.scatter.transport.ScatterFrameTransport |
| extensions | `com.chua.common.support.serialize.DeserializationPolicy` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.serialize.DeserializationPolicy |
| extensions | `com.chua.common.support.task.backup.BackupStrategy` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.task.backup.BackupStrategy |
| extensions | `com.chua.common.support.task.clean.CleanTrigger` | 6 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.task.clean.CleanTrigger |
| extensions | `com.chua.common.support.task.idempotent.IdempotentProvider` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.task.idempotent.IdempotentProvider |
| extensions | `com.chua.common.support.task.message.MessagePush` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.task.message.MessagePush |
| extensions | `com.chua.common.support.task.script.ScriptProvider` | 7 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.task.script.ScriptProvider |
| extensions | `com.chua.common.support.vector.RuntimeDetector` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.vector.RuntimeDetector |
| extensions | `com.chua.common.support.vector.VectorStorageProvider` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.vector.VectorStorageProvider |
| extensions | `com.chua.common.support.wal.WalFileSystem` | 4 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/extensions/com.chua.common.support.wal.WalFileSystem |
| services | `com.chua.common.support.base.serialize.Serialization` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.base.serialize.Serialization |
| services | `com.chua.common.support.collection.wrap.CollectionBackend` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.collection.wrap.CollectionBackend |
| services | `com.chua.common.support.image.ImageProcessor` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.image.ImageProcessor |
| services | `com.chua.common.support.network.discovery.ServiceDiscovery` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.network.discovery.ServiceDiscovery |
| services | `com.chua.common.support.network.server.Server` | 11 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.network.server.Server |
| services | `com.chua.common.support.probability.ProbabilityCollision` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.probability.ProbabilityCollision |
| services | `com.chua.common.support.service.ServiceManager` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.service.ServiceManager |
| services | `com.chua.common.support.service.ServiceProcessTracker` | 1 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.service.ServiceProcessTracker |
| services | `com.chua.common.support.task.script.ScriptProvider` | 2 | utils-support-core-parent/utils-support-common-starter/src/main/resources/META-INF/services/com.chua.common.support.task.script.ScriptProvider |

## 3A. 网络 Server 公共能力架构图

```mermaid
flowchart LR
  S["L1 · Server SPI / ServerBuilder"] --> A["L2 · Server 实现\nHTTP / TCP / UDP / WS / Proxy / Sync"]
  A --> R["L3 · ServerRequest / ServerResponse\n头 / Body / keep-alive / FilterChain"]
  R --> F["公共网络热路径\n解析 / 过滤 / 包装 / 背压 / 中继"]
  F --> I["L4 · IoTransportProvider\nIoBackendResolver"]
  I --> JN["JDK_NIO / JDK_HTTP"]
  I --> JA["JDK_AIO\nIOCP / Linux epoll"]
  I --> NT["NETTY family\nNIO / epoll / kqueue / io_uring"]
  I --> VX["Vert.x event loop\ntransport family=NETTY"]
```

| 公共能力 | 证据状态 | 说明 |
|---|---|---|
| 请求方法/头/keep-alive 判定 | 支持 | NIO/AIO 共用请求契约；方法与头名已有缓存/ASCII 快路径 |
| 过滤器链 | 支持 | `ServerFilterManager` + `DefaultReactiveFilterChain`；静态适配器路径优化已做，后续 A/B 以 CPU/请求为主 |
| 请求体 | 支持 | 全量与流式两套契约；NIO/JDK/Netty/Vert.x 流式路径已完成分阶段收口 |
| 原生 OS 传输 | 支持 | 位于 L4 `IoTransportProvider` 后端选择层；Windows AIO/IOCP、Linux NIO/epoll；io_uring 在当前 Netty 栈不可用 |
| 代理双向中继 | 支持 | AIO HTTP 响应统一 `RespPump`，第二读者 `ReadPendingException` 缺陷已修并上线 |
| 统一默认 Bean 覆盖 | 适用 | 网络模块主要使用 SPI/构造器；宿主自定义 transport/filter 应通过配置或容器优先级，不回改 starter |

> **性能结论**：TCP 帧路径实测可到约 7~8 µs/请求，Java 本身不是瓶颈；HTTP 多出的成本集中在请求头/响应包装与过滤器链。Vert.x raw vs 适配层放宽门禁的结果因系统负载漂移过大，只留作未定论记录，不能引用为性能结论。
>
> **层级辨析**：Server SPI/ServerBuilder 选择 HTTP、TCP、WebSocket、代理等服务实现；IOCP/epoll/kqueue/io_uring 是实现内部的 L4 I/O 后端概念，不是 Server SPI 子类或服务类型。

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
