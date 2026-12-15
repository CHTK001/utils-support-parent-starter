# utils-support-agnes-starter

> **现状：只有 `pom.xml`，没有源码。** `src/main/java/com/chua/agnes/support/` 与门面包 `com.chua.common.support.register` 在当前工作区都是空目录，模块构建产出的是空 jar；pom 描述的能力**尚未落地**。本 README 只记录事实，不要把本模块当成可用能力。

## 目录现状

```
utils-support-agnes-starter/
  pom.xml                     ← 已登记进 utils-support-network-parent 的 <modules>
  src/main/java/com/chua/agnes/support/    ← 空目录（无 .java）
  src/main/resources/                      ← 空
  docs/MODULE.md
```

## pom 声明的意图（未实现）

仓库内 `pom.xml` 的 `<description>` 写的是：

> Agnes AI 自动注册：CDP 浏览器获取人机验证票据，PolledDirectory 全自动接收邮箱验证码。门面契约在 utils-support-common-starter 的 com.chua.common.support.register 包。

但：

- `utils-support-common-starter/src/main/java/com/chua/common/support/register` 只有空目录，没有任何契约类；
- 本模块没有实现类、没有 SPI 索引（`META-INF/extensions` / `META-INF/services` 均不存在）；
- 依赖只有 `utils-support-common-starter`，没有 CDP/浏览器/邮件客户端实现依赖。

因此 `ServiceProvider` 目录里不会出现任何 agnes 相关实现，调用方无法取用。

## 影响

- `utils-support-network-parent` 仍登记本模块，`mvn install` 会产出一个只有 `MANIFEST.MF` 的空 jar；不会失败，但也没有任何能力。
- 任何尝试按「自动注册」「邮箱验证码轮询」使用 agnes 的代码都会失败，而且失败点在「类/实现不存在」，不是配置问题。

## 处置建议（需要仓库负责人决定）

1. **恢复能力**：补回 `com.chua.common.support.register` 门面契约 + 本模块实现 + SPI 索引，并附真实链路验收（CDP 取票 + 邮箱收码）；
2. **下线占位模块**：从 `utils-support-network-parent/pom.xml` 的 `<modules>` 移除本模块，删除空目录与 pom，本 README 随之删除；
3. 不要保留「能为空、描述照写」的状态——它会让读者与构建结果都产生错误预期。

在任一处置完成前，本模块不在根 README 里标为可用能力。

返回 [网络、浏览器与协议分组](../README.md)。
