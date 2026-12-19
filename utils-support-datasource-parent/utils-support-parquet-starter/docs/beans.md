# utils-support-parquet-starter · Spring Bean 清单

> 从 `@Configuration` / `@AutoConfiguration` 类中的 `@Bean` 方法自动抽取（2026-12-18）。条件装配的生效判断以宿主环境为准。

| Bean 名称 | 返回类型 | 声明类 | 条件 | 位置 |
| --- | --- | --- | --- | --- |
| `parquetToRdbmsMigrator` | `ParquetToRdbmsMigrator` | AdditionalPluginsConfiguration | `@ConditionalOnBean(JdbcTemplate.class)`<br>`@ConditionalOnMissingBean(name = "parquetToRdbmsMigrator")` | utils-support-datasource-parent/utils-support-parquet-starter/src/main/java/com/chua/parquet/support/migration/AdditionalPluginsConfiguration.java:32 |
| `rdbmsToParquetMigrator` | `RdbmsToParquetMigrator` | AdditionalPluginsConfiguration | `@ConditionalOnBean(JdbcTemplate.class)`<br>`@ConditionalOnMissingBean(name = "rdbmsToParquetMigrator")` | utils-support-datasource-parent/utils-support-parquet-starter/src/main/java/com/chua/parquet/support/migration/AdditionalPluginsConfiguration.java:45 |
| `migrationService` | `MigrationService` | MigrationAutoConfiguration | `@ConditionalOnMissingBean` | utils-support-datasource-parent/utils-support-parquet-starter/src/main/java/com/chua/parquet/support/migration/MigrationAutoConfiguration.java:37 |

共 **3** 个 `@Bean`。宿主可用 `ApplicationContext#getBeanNamesForType` 复核实际装配结果。
