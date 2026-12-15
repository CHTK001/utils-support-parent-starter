# utils-support-supabase-starter

> **现状：源码缺失，未在 reactor 中。** 本目录当前只剩 `target/` 下的旧构建产物（`utils-support-supabase-starter-4.0.0.51.jar`），`pom.xml` 与 `src/` 源码在早前的 `git clean` 中丢失；父 POM `utils-support-datasource-parent/pom.xml` 已把本模块注释掉（并在注释里写明原因）。本 README 只记录事实，不代表该模块可直接使用。

## 目录里还剩什么

```
utils-support-supabase-starter/
  src/main/java/com/chua/supabase/support/engine/      ← 空目录（.class 目录结构残留，无 .java）
  src/main/resources/META-INF/extensions/             ← 空目录
  target/utils-support-supabase-starter-4.0.0.51.jar  ← 旧产物（24 KB）
```

## 旧产物里能确认的能力

据 jar 内嵌的 `META-INF/maven/.../pom.xml` 与类清单：

| 项 | 内容 |
| --- | --- |
| 定位 | Supabase 数据访问适配：经 PostgREST（`/rest/v1`）实现 Engine 的查询、分页、计数、插入、条件更新与条件删除 |
| SPI | `com.chua.common.support.lang.datasource.engine.Engine` → `supabase=com.chua.supabase.support.engine.SupabaseEngine` |
| 主要类 | `SupabaseEngine`（含 `Response` 内部类与多个匿名回调）、`SupabaseEngineDataSource` |
| 依赖 | `utils-support-common-starter`（compile）、`utils-support-datasource-starter`（provided，宿主提供） |

以上来自旧 jar 的元数据，**不是**当前源码结论。

## 为什么不能用

- `mvn -pl utils-support-datasource-parent/utils-support-supabase-starter ...` 无法执行：没有 `pom.xml`，也没有 `src/main/java`。
- 父 POM 已注释该模块，reactor 不包含它；根 README 的模块总数与分组计数也不再把它算作编译器模块。
- 旧 jar 无法从本仓库重建，与其它模块版本漂移时没有任何一致性保证。

## 恢复路径

1. 从 `D:\maven-repo` 同版本 jar 反编译回填源码（本仓库既有的恢复口径：CFR `--hideutf false` 出真实中文、`-proc:full` 供 lombok，再逐处修正伪码）；
2. 补回 `pom.xml`（可直接用 jar 内嵌的 `META-INF/maven/.../pom.xml` 作为基线）；
3. 在 `utils-support-datasource-parent/pom.xml` 取消注释 `<module>`；
4. `mvn -o -q -pl utils-support-datasource-parent/utils-support-supabase-starter -am clean compile` 通过后再更新本 README 为真实能力文档。

未完成上述步骤前，不要在任何 POM 里引用 `com.chua:utils-support-supabase-starter`。

返回 [数据库与查询引擎分组](../README.md)。
