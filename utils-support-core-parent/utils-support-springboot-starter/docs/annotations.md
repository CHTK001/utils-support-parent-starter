# utils-support-springboot-starter · 注解说明与使用流程

> 从源码自动统计（2026-12-18）：只列本模块实际出现的注解。

| 注解 | 次数 | 示例位置 |
| --- | --- | --- |
| `@ConfigurationProperties` | 4 | `utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/properties/ClusterProperties.java:39`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/properties/CollapseProperties.java:14`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/properties/LockProperties.java:16` |
| `@AutoConfiguration` | 8 | `utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CircuitBreakerAutoConfiguration.java:18`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/ClusterAutoConfiguration.java:33`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CollapseAutoConfiguration.java:28` |
| `@Import` | 1 | `utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/UtilsSpringBootAutoConfiguration.java:30` |
| `@ConditionalOnProperty` | 4 | `utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/ClusterAutoConfiguration.java:34`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CollapseAutoConfiguration.java:30`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/LockAutoConfiguration.java:26` |
| `@ConditionalOnClass` | 6 | `utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CircuitBreakerAutoConfiguration.java:19`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CollapseAutoConfiguration.java:29`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/LockAutoConfiguration.java:25` |
| `@ConditionalOnMissingBean` | 18 | `utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CircuitBreakerAutoConfiguration.java:28`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/CollapseAutoConfiguration.java:41`<br>`utils-support-core-parent/utils-support-springboot-starter/src/main/java/com/chua/springboot/support/autoconfigure/DispatcherAutoConfiguration.java:26` |

## 使用流程（按注解）

### `@ConfigurationProperties` 配置绑定

1. 前缀见 `docs/configuration.md`。
2. 在 `application.yml` 写同前缀键；字段名按 kebab-case 绑定。
3. 宿主需 `@EnableConfigurationProperties` 或 `@ConfigurationPropertiesScan` 注册该属性类（本模块已用 `@AutoConfiguration` 登记时由自动配置完成）。

> 若本模块使用 `@AutoConfiguration`，其类必须同时登记在 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`（文件名本身就是契约，写错整份文件不被读取）。
