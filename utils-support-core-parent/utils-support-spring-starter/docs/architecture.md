# utils-support-spring-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 52 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Configuration["Configuration · 3"]
  L_Provider["Provider · 1"]
  L_Configuration -.-> L_Provider
```

| 层 | 文件数 |
| --- | --- |
| Configuration | 3 |
| Provider | 1 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_spring_support_convert["com.chua.spring.support.convert · 15"]
  P_com_chua_spring_support_proxy["com.chua.spring.support.proxy · 9"]
  P_com_chua_spring_support_objects["com.chua.spring.support.objects · 7"]
  P_com_chua_spring_support_aop["com.chua.spring.support.aop · 6"]
  P_com_chua_spring_support_configuration["com.chua.spring.support.configuration · 6"]
  P_com_chua_spring_support_utils["com.chua.spring.support.utils · 3"]
  P_com_chua_spring_support_plugin["com.chua.spring.support.plugin · 2"]
  P_com_chua_spring_support_annotation["com.chua.spring.support.annotation · 1"]
  P_com_chua_spring_support_expression["com.chua.spring.support.expression · 1"]
  P_com_chua_spring_support_lang["com.chua.spring.support.lang · 1"]
  P_com_chua_spring_support_network["com.chua.spring.support.network · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.expression.ExpressionResolver` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.expression.ExpressionResolver |
| extensions | `com.chua.common.support.lang.placeholder.PlaceholderResolver` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.lang.placeholder.PlaceholderResolver |
| extensions | `com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.server.parser.ServerHandlerAnnotationParser |
| extensions | `com.chua.common.support.objects.environment.ConfigSourceProvider` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.environment.ConfigSourceProvider |
| extensions | `com.chua.common.support.objects.inject.BeanDefinitionConfigInjector` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionConfigInjector |
| extensions | `com.chua.common.support.objects.inject.BeanDefinitionMethodInjector` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionMethodInjector |
| extensions | `com.chua.common.support.objects.inject.BeanDefinitionServiceInjector` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.inject.BeanDefinitionServiceInjector |
| extensions | `com.chua.common.support.objects.register.BeanDefinitionRegister` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.register.BeanDefinitionRegister |
| extensions | `com.chua.common.support.objects.resolver.BeanConstructorResolver` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.objects.resolver.BeanConstructorResolver |
| extensions | `com.chua.common.support.proxy.annotation.MethodAnnotationIntercept` | 8 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/extensions/com.chua.common.support.proxy.annotation.MethodAnnotationIntercept |
| services | `com.chua.common.support.utils.AnnotationDefinitionResolver` | 1 | utils-support-core-parent/utils-support-spring-starter/src/main/resources/META-INF/services/com.chua.common.support.utils.AnnotationDefinitionResolver |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
