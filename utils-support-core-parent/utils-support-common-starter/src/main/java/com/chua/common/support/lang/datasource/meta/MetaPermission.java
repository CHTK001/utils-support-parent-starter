package com.chua.common.support.lang.datasource.meta;

import com.chua.common.support.lang.datasource.meta.model.PermissionDef;

import java.util.List;

/**
 * 权限元数据操作接口。
 * <p>
 * 提供数据库用户权限的查询、授予、撤销等链式操作。
 * </p>
 * <p>
 * <b>作用域由 {@link #onTable}/{@link #onColumn} 决定，不是可选装饰</b>：
 * 不调用任何一个 = 全局权限（等价 MySQL 的 {@code ON *.*}）；{@code onTable("t")} =
 * 该表；{@code onColumn("t","c")} = 该表的该列。实现<strong>必须</strong>按调用方指定的作用域下发，
 * 把表级授权静默升级成全局授权属于安全缺陷——授权范围变大而调用方看不出来。
 * 不支持的作用域必须显式抛 {@link UnsupportedOperationException}，不能默默忽略。
 * </p>
 * <p>
 * 使用示例：
 * <pre>{@code
 * // 列出指定用户的权限
 * List<PermissionDef> perms = engine.meta().permission().listByUser("app_user");
 *
 * // 授予表级权限
 * engine.meta().permission()
 *     .onTable("orders")
 *     .grant("SELECT, INSERT, UPDATE")
 *     .toUser("app_user")
 *     .execute();
 *
 * // 撤销列级权限
 * engine.meta().permission()
 *     .onColumn("orders", "salary")
 *     .revoke("UPDATE")
 *     .fromUser("app_user")
 *     .execute();
 *
 * // 授予全局权限（不调用 onTable/onColumn）
 * engine.meta().permission()
 *     .grant("SELECT")
 *     .toUser("report_user")
 *     .execute();
 *
 * // 列出当前库的全部权限
 * List<PermissionDef> all = engine.meta().permission().list();
 * }</pre>
 * </p>
 * <p>
 * <b>链式入口是有状态的</b>：{@code onTable/toUser} 修改的是本实例的字段，
 * 同一个 {@code MetaPermission} 实例不宜在多线程间共享，也不宜在一次作用域用完后
 * 直接复用于另一种作用域（先显式重设，或重新取 {@code engine.meta().permission()}）。
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public interface MetaPermission {

    /**
     * 列出当前数据库下的所有权限记录。
     *
     * @return 权限定义列表
     */
    List<PermissionDef> list();

    /**
     * 列出指定用户的所有权限。
     *
     * @param username 用户名
     * @return 权限定义列表
     */
    List<PermissionDef> listByUser(String username);

    /**
     * 指定目标用户进行授权/取消授权操作。
     *
     * @param username 用户名
     * @return this
     */
    MetaPermission toUser(String username);

    /**
     * 指定目标表进行授权/取消授权操作。
     *
     * @param tableName 表名
     * @return this
     */
    MetaPermission onTable(String tableName);

    /**
     * 指定目标列进行授权/取消授权操作。
     *
     * @param tableName 表名
     * @param columnName 列名
     * @return this
     */
    MetaPermission onColumn(String tableName, String columnName);

    /**
     * 授予权限（链式构建器）。
     *
     * @param privileges 权限列表，如 {@code "SELECT, INSERT"}
     * @return 授予权限构建器
     */
    GrantBuilder grant(String privileges);

    /**
     * 撤销权限（链式构建器）。
     *
     * @param privileges 权限列表，如 {@code "SELECT"}
     * @return 撤销权限构建器
     */
    RevokeBuilder revoke(String privileges);
}
