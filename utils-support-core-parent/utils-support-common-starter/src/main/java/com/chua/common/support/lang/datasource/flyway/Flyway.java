package com.chua.common.support.lang.datasource.flyway;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;

import java.nio.file.Path;

/**
 * 数据库迁移接口，提供类似 Flyway 的 SQL 脚本版本化管理能力。
 *
 * <p>规范命名的迁移脚本（{@code V{版本}__{描述}.sql}）按版本升序执行，
 * 已应用的迁移记录在版本历史表中，重复 {@link #migrate()} 不会重复执行。</p>
 *
 * <p>本接口为 SPI 扩展点：{@code utils-support-common-starter} 提供默认实现
 * {@link DefaultFlyway}；业务方可通过 {@code @Spi("flyway")} + 更高 {@code order}
 * 注册增强实现（如 {@code utils-support-flyway-starter}），统一通过
 * {@code Engine#flyway()} 获取，接口常量 {@link #SPI_NAME} 作为扩展名。</p>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * Engine engine = Engine.create("h2");
 * engine.flyway()
 *     .location("classpath:db/migration")
 *     .migrate();
 * }</pre>
 *
 * <h2>迁移脚本命名</h2>
 * <ul>
 *   <li>{@code V1__create_user.sql}</li>
 *   <li>{@code V2__add_index.sql}</li>
 *   <li>{@code V3__update_orders.sql}</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Spi(Flyway.SPI_NAME)
public interface Flyway {
    /**
     * SPI 名称
     */
    String SPI_NAME = "flyway";

    /**
     * 添加迁移脚本位置。
     * <p>支持文件系统路径（{@code /path/to/migrations}）与 classpath 前缀（{@code classpath:db/migration}）。</p>
     *
     * @param location 脚本位置
     * @return this
     */
    Flyway location(String location);

    /**
     * 设置版本与描述的分隔符，默认 {@code __}。
     *
     * @param separator 分隔符
     * @return this
     */
    Flyway separator(String separator);

    /**
     * 设置目标数据库协议名，启用 {@link ScriptConverter} SPI 方言转换。
     * <p>执行链：原始脚本 --拆分--> 语句列表 --{@code ScriptConverter.convert(protocol)}-->
     * 转换后语句列表 --执行--> 目标库。{@link DefaultFlyway} 与
     * {@code DataSourceFlyway} 均按此约定实现；协议为空表示脚本已按目标库原生方言编写。</p>
     * <p>接口默认实现为空操作（仅适用于本身不做方言处理的实现），因此跨实现的可移植用法是
     * 通过 {@code Engine#flyway()} 取得实例后调用本方法。</p>
     *
     * @param protocol 数据库协议名（如 {@code sqlite}、{@code postgresql}、{@code oracle}）
     * @return this
     */
    default Flyway protocol(String protocol) {
        return this;
    }

    /**
     * 设置语句级容错开关。
     *
     * <p>开启后，单条语句因方言差异执行失败时跳过并记录失败语句，不中断整体迁移；
     * 关闭时任一语句失败即中断并抛出异常。调用
     * {@link #getFailedStatements()} 可取回被容错跳过的失败语句用于日志与排查。</p>
     *
     * <p>接口默认实现为空操作：{@link DefaultFlyway} 按整脚本粒度执行、不做语句级容错，
     * 因此该开关仅在支持语句级容错的实现（如 {@code DataSourceFlyway}）中生效。
     * 跨实现的可移植用法是通过 {@code Engine#flyway()} 取得实例后调用本方法。</p>
     *
     * @param value true=单条语句失败时跳过并记录，false=失败即中断
     * @return this
     */
    default Flyway continueOnError(boolean value) {
        return this;
    }

    /**
     * 获取最近一次迁移中被语句级容错跳过的失败语句。
     *
     * <p>接口默认实现返回空列表，表示该实现不做语句级容错、不存在被跳过的语句。</p>
     *
     * @return 失败语句列表（不可变），无失败语句时为空列表
     */
    default java.util.List<String> getFailedStatements() {
        return java.util.List.of();
    }

    /**
     * 获取最近一次迁移的失败语句及原因。
     *
     * @return 语句到异常信息的不可变映射；实现未提供诊断时为空
     */
    default java.util.Map<String, String> getFailureReasons() {
        return java.util.Map.of();
    }

    /**
     * 获取迁移信息，包含已应用与待应用的脚本。
     *
     * @return 迁移信息列表（按版本升序）
     */
    java.util.List<MigrationInfo> info();

    /**
     * 执行所有未应用的迁移脚本。
     *
     * @return 本次执行的脚本数量
     */
    int migrate();

    /**
     * 仅执行结构脚本（建表 / 索引 / 兼容 ALTER），不执行初始化数据脚本。
     * <p>按仓库 SQL 规范，结构脚本命名固定为 {@code V{版本}__init_all_{模块}.sql}，
     * 由 {@code spring-support-datasource-starter} 在启动编排阶段调用；
     * 数据脚本 {@code V{版本}__initdata_all_{模块}.sql} 交由 {@link #migrateInitData()}。</p>
     * <p>接口默认实现退化为 {@link #migrate()}，仅适用于本身不做脚本类型区分的实现。</p>
     *
     * @return 本次执行的脚本数量
     */
    default int migrateInit() {
        return migrate();
    }

    /**
     * 仅执行初始化数据脚本（INSERT / 初始化 UPDATE），不执行结构脚本。
     * <p>接口默认实现退化为 {@link #migrate()}，仅适用于本身不做脚本类型区分的实现。</p>
     *
     * @return 本次执行的脚本数量
     */
    default int migrateInitData() {
        return migrate();
    }

    /**
     * 执行单个 SQL 脚本文件，不纳入版本记录。
     *
     * @param script 脚本文件
     * @return 执行语句数量
     */
    int execute(Path script);
}
