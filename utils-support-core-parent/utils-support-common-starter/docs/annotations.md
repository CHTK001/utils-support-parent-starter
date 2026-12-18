# utils-support-common-starter · 注解说明与使用流程

> 从源码自动统计（2026-12-18）：只列本模块实际出现的注解。

| 注解 | 次数 | 示例位置 |
| --- | --- | --- |
| `@Spi` | 410 | `utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/ai/chat/aggregate/AggregateChatClient.java:64`<br>`utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/ai/chat/aggregate/strategy/CostRouterStrategy.java:25`<br>`utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/ai/chat/aggregate/strategy/FailoverRouterStrategy.java:18` |
| `@ConfigurationProperties` | 1 | `utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/apm/OtnlBackend.java:7` |
| `@RestController` | 3 | `utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/reflect/AnnotationDefinition.java:22`<br>`utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/reflect/AnnotationDefinitionUtils.java:26` |
| `@Component` | 4 | `utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/reflect/AnnotationDefinition.java:23`<br>`utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/reflect/AnnotationDefinitionUtils.java:26` |
| `@Job` | 3 | `utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/task/script/java/JavaScriptProvider.java:41` |
| `@ConditionalOnProperty` | 1 | `utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/spi/annotations/ConditionalOnProperty.java:28` |
| `@ConditionalOnClass` | 2 | `utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/bean/JsonPathBeanPath.java:19`<br>`utils-support-core-parent/utils-support-common-starter/src/main/java/com/chua/common/support/lang/bean/XmlPathBeanPath.java:18` |

## 使用流程（按注解）

### `@Spi` 扩展点

1. 实现接口并在类上加 `@Spi("别名")`。
2. 在 `src/main/resources/META-INF/extensions/<接口全限定名>` 登记：`别名=实现类FQN`（或裸 FQN）。
3. 消费方用 `ServiceProvider.of(接口).getExtension("别名")` 取用；有构造参数时用 `getNewExtension("别名", args...)`。
4. 未登记索引的实现不会被发现（同包实现可被同包扫描发现）。

### `@ConfigurationProperties` 配置绑定

1. 前缀见 `docs/configuration.md`。
2. 在 `application.yml` 写同前缀键；字段名按 kebab-case 绑定。
3. 宿主需 `@EnableConfigurationProperties` 或 `@ConfigurationPropertiesScan` 注册该属性类（本模块已用 `@AutoConfiguration` 登记时由自动配置完成）。

### `@RestController` / `@RequestMapping`

1. 控制器自动扫描需宿主组件扫描到本模块包，或经本模块 `@AutoConfiguration` 的 `@ComponentScan` 注册。
2. 路由基础路径见 `docs/architecture.md` 的控制器表；鉴权用 `@Permission` / `@TokenForIgnore` 二选一，不留裸端点。

### `@Job` 调度任务

1. 类实现 `JobHandler`（或对应契约）并加 `@Job(name = "...")`。
2. 由 `spring-support-job-starter` 扫描注册，经 asynctask 底座执行；`plugin.job.*` 控制选主与并发。

> 若本模块使用 `@AutoConfiguration`，其类必须同时登记在 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`（文件名本身就是契约，写错整份文件不被读取）。
