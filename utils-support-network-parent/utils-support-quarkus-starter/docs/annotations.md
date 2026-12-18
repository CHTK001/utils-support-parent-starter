# utils-support-quarkus-starter · 注解说明与使用流程

> 从源码自动统计（2026-12-18）：只列本模块实际出现的注解。

| 注解 | 次数 | 示例位置 |
| --- | --- | --- |
| `@Spi` | 6 | `utils-support-network-parent/utils-support-quarkus-starter/src/main/java/com/chua/quarkus/support/network/QuarkusServerHandlerAnnotationParser.java:35`<br>`utils-support-network-parent/utils-support-quarkus-starter/src/main/java/com/chua/quarkus/support/objects/inject/impl/QuarkusBeanDefinitionConfigInjector.java:26`<br>`utils-support-network-parent/utils-support-quarkus-starter/src/main/java/com/chua/quarkus/support/objects/inject/impl/QuarkusBeanDefinitionMethodInjector.java:22` |
| `@ConditionalOnClass` | 1 | `utils-support-network-parent/utils-support-quarkus-starter/src/main/java/com/chua/quarkus/support/network/QuarkusServerHandlerAnnotationParser.java:36` |

## 使用流程（按注解）

### `@Spi` 扩展点

1. 实现接口并在类上加 `@Spi("别名")`。
2. 在 `src/main/resources/META-INF/extensions/<接口全限定名>` 登记：`别名=实现类FQN`（或裸 FQN）。
3. 消费方用 `ServiceProvider.of(接口).getExtension("别名")` 取用；有构造参数时用 `getNewExtension("别名", args...)`。
4. 未登记索引的实现不会被发现（同包实现可被同包扫描发现）。

> 若本模块使用 `@AutoConfiguration`，其类必须同时登记在 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`（文件名本身就是契约，写错整份文件不被读取）。
