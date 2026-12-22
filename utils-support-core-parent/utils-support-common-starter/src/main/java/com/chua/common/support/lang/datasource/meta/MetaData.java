package com.chua.common.support.lang.datasource.meta;


/**
 * 元数据统一操作入口。
 * <p>
 * 通过 {@link com.chua.common.support.lang.datasource.engine.Engine#meta()} 获取，
 * 提供表、视图、索引、触发器、存储过程、外键、搜索引擎索引的统一 CRUD 接口。
 * </p>
 * <p>
 * 使用示例：
 * <pre>{@code
 * // 获取表定义
 * TableDef user = engine.meta().table("user").get();
 *
 * // 链式建表
 * TableDef created = engine.meta().table()
 *     .create("user")
 *     .column("id", "BIGINT").primaryKey().autoIncrement()
 *     .column("name", "VARCHAR(100)").notNull()
 *     .execute();
 *
 * // 创建索引
 * engine.meta().index().onTable("user")
 *     .create("idx_name")
 *     .column("name")
 *     .type("BTREE")
 *     .execute();
 *
 * // 创建视图
 * ViewDef v = engine.meta().view("v_user")
 *     .definition("select id, name from user where status = 1")
 *     .orReplace()
 *     .execute();
 * }</pre>
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public interface MetaData {

    /**
     * 获取表元数据操作入口。
     *
     * @return 表操作接口
     */
    MetaTable table();

    /**
     * 获取指定表的元数据操作入口。
     *
     * @param tableName 表名
     * @return 表操作接口
     */
    MetaTable table(String tableName);

    /**
     * 获取视图元数据操作入口。
     *
     * @return 视图操作接口
     */
    MetaView view();

    /**
     * 获取指定视图的元数据操作入口。
     *
     * @param viewName 视图名
     * @return 视图操作接口
     */
    MetaView view(String viewName);

    /**
     * 获取索引入口。
     *
     * @return 索引操作接口
     */
    MetaIndex index();

    /**
     * 获取指定索引入口。
     *
     * @param indexName 索引名
     * @return 索引操作接口
     */
    MetaIndex index(String indexName);

    /**
     * 获取触发器操作入口。
     *
     * @return 触发器操作接口
     */
    MetaTrigger trigger();

    /**
     * 获取指定触发器操作入口。
     *
     * @param triggerName 触发器名
     * @return 触发器操作接口
     */
    MetaTrigger trigger(String triggerName);

    /**
     * 获取存储过程操作入口。
     *
     * @return 存储过程操作接口
     */
    MetaProcedure procedure();

    /**
     * 获取指定存储过程操作入口。
     *
     * @param procedureName 存储过程名
     * @return 存储过程操作接口
     */
    MetaProcedure procedure(String procedureName);

    /**
     * 获取外键操作入口。
     *
     * @return 外键操作接口
     */
    MetaForeignKey fk();

    /**
     * 获取指定外键操作入口。
     *
     * @param fkName 外键名
     * @return 外键操作接口
     */
    MetaForeignKey fk(String fkName);

    /**
     * 获取用户操作入口。
     *
     * @return 用户操作接口
     */
    MetaUser user();

    /**
     * 获取权限操作入口。
     *
     * @return 权限操作接口
     */
    MetaPermission permission();

    /**
     * 获取搜索引擎索引操作入口。
     *
     * @return 搜索引擎索引操作接口
     */
    MetaSearch search();

    /**
     * 获取指定搜索引擎索引操作入口。
     *
     * @param indexName 索引名
     * @return 搜索引擎索引操作接口
     */
    MetaSearch search(String indexName);

    // ==================== 能力位 ====================

    /**
     * 当前元数据实现是否支持用户管理。
     *
     * <p>默认 false：能力位必须由实现方显式声明，调用方据此决定是否渲染
     * 「用户」页签或发起相关调用，不要用 try-catch {@link UnsupportedOperationException}
     * 做流程判断。声明支持却仍抛异常属于实现缺陷。</p>
     *
     * @return true 表示 {@link #user()} 可用
     */
    default boolean supportsUser() {
        return false;
    }

    /**
     * 当前元数据实现是否支持索引管理。
     *
     * @return true 表示 {@link #index()} 可用
     */
    default boolean supportsIndex() {
        return false;
    }

    /**
     * 当前元数据实现是否支持触发器管理。
     *
     * @return true 表示 {@link #trigger()} 可用
     */
    default boolean supportsTrigger() {
        return false;
    }

    /**
     * 当前元数据实现是否支持权限管理。
     *
     * <p>与 {@link #supportsUser()} 分开表达：不少数据库能管用户却不能安全地管授权
     * （例如 H2/SQLite 没有权限模型，PostgreSQL 的授权涉及 role 继承与默认权限），
     * 合用一个能力位会让调用方被迫接受「有用户就一定有权限」的错误假设。</p>
     *
     * <p>默认 false。声明 true 的实现必须保证 {@link #permission()} 返回的对象
     * 在 {@code list/onTable/onColumn/grant/revoke} 上都能真正工作；只实现了查询、
     * 写操作会抛异常的实现不得声明 true。</p>
     *
     * @return true 表示 {@link #permission()} 可用
     */
    default boolean supportsPermission() {
        return false;
    }

    /**
     * 当前元数据实现是否支持外键管理。
     *
     * <p>默认 false。声明 true 时 {@link #fk()} 必须可用，但读与写的能力可以不对称——
     * 例如 SQLite 能读外键、却无法 {@code ALTER TABLE ... DROP CONSTRAINT}。
     * 这种情形由实现按具体调用抛 {@link UnsupportedOperationException} 说明原因，
     * 能力位只回答「{@code fk()} 这个入口能不能拿到对象」。</p>
     *
     * @return true 表示 {@link #fk()} 可用
     */
    default boolean supportsForeignKey() {
        return false;
    }

    /**
     * 当前元数据实现是否支持存储过程/函数管理。
     *
     * <p>默认 false。声明 true 时 {@link #procedure()} 必须可用。注意
     * {@code procedure()} 返回对象不等于该库真有「存储过程」——部分库（如某些
     * 新式嵌入式/分析型库）只有函数没有过程，实现可以只覆盖函数部分并在
     * 过程专属调用上显式拒绝。</p>
     *
     * @return true 表示 {@link #procedure()} 可用
     */
    default boolean supportsProcedure() {
        return false;
    }

    /**
     * 当前元数据实现是否支持搜索引擎索引管理。
     *
     * <p>默认 false。与 {@link #index()} 区分：那边是数据库自身的 B-Tree/哈希索引，
     * 这边是全文/向量检索索引（RediSearch、Lucene、Elasticsearch 之类）。
     * 普通关系库即使支持 {@code index()} 也通常不支持 {@code search()}。</p>
     *
     * @return true 表示 {@link #search()} 可用
     */
    default boolean supportsSearch() {
        return false;
    }
}
