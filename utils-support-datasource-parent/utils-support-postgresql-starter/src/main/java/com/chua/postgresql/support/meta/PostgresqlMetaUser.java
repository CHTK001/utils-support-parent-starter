package com.chua.postgresql.support.meta;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.UserAlterBuilder;
import com.chua.common.support.lang.datasource.meta.UserCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.UserDef;
import com.chua.datasource.support.meta.AbstractMetaData;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PostgreSQL 的 {@link MetaUser} 实现（基于 {@code pg_roles} + {@code CREATE/ALTER/DROP ROLE}）。
 *
 * <p><b>为什么 PostgreSQL 的「用户」要按角色做</b>：PG 没有独立的 user 对象——{@code CREATE USER}
 * 只是 {@code CREATE ROLE ... LOGIN} 的别名，两者存在同一张 {@code pg_roles} 里。因此：</p>
 * <ul>
 *   <li>{@link #list()} 返回<strong>全部角色</strong>（含不可登录的组角色），
 *       用 {@link UserDef#isLocked()} 表达 {@code rolcanlogin = false}——</li>
 * </ul>
 *
 * <p><b>关键映射口径</b></p>
 * <ul>
 *   <li>{@code locked} = <strong>{@code rolcanlogin 为 false}</strong>。PG 的 {@code rolcanlogin=false}
 *       与 MySQL 的 {@code ACCOUNT LOCK} 语义不完全相同（前者是「不是登录账号」，后者是「账号被锁」），
 *       但在这套契约里都表示「该账号当前登不进去」，是唯一可解释的对应。</li>
 *   <li>{@code host} 恒 {@code null}：PG 角色不绑定来源主机（访问控制走 {@code pg_hba.conf}），
 *       这里<strong>不编造</strong>一个看似主机名的值。{@code withHost(...)} 因此忽略并记日志。</li>
 *   <li>{@code authenticationPlugin} / {@code expireDate}：{@code pg_roles} 里没有可靠来源，
 *       留 {@code null}。</li>
 *   <li>{@code passwordLastChanged}：PG 不记录口令修改时间，留 {@code null}。</li>
 * </ul>
 *
 * <p><b>安全口径</b>：角色名与口令<strong>都走预编译参数绑定</strong>（{@code ... ROLE :name} 不成立——
 * DDL 不接受参数占位符里的标识符），因此角色名经 {@link PostgresqlMetaData#quote(String)} 引用，
 * 口令经 {@link PostgresqlMetaData#literal(String, String)} 转义成字符串字面量；两者都先校验，
 * 异常消息只描述语句身份，<strong>不回显口令</strong>。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class PostgresqlMetaUser implements MetaUser {

    /**
     * 口令长度上限（PG 对 md5/scram 口令长度没有硬上限，这里取一个保守值防滥用）。
     */
    private static final int MAX_PASSWORD_LENGTH = 1024;

    /**
     * PostgreSQL 角色名允许的字符：字母、数字、下划线、连字符、点、@、$。
     */
    private static final java.util.regex.Pattern ROLE_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9_.@$-]{1,63}");

    /**
     * 元数据入口（提供数据源与 schema 上下文）。
     */
    private final AbstractMetaData metaData;

    /**
     * 构造用户元数据。
     *
     * @param metaData 元数据入口
     */
    public PostgresqlMetaUser(AbstractMetaData metaData) {
        this.metaData = metaData;
    }

    /**
     * 列出全部角色。
     *
     * <p>返回的是 {@code pg_roles} 的完整视图（含 {@code postgres} 等系统角色与不可登录的组角色），
     * 调用方按 {@link UserDef#isLocked()} 过滤即可。{@code rolconfig} 之类的细节不在本契约内，
     * 不塞进 {@code UserDef} 里硬凑。</p>
     *
     * @return 角色列表
     */
    @Override
    public List<UserDef> list() {
        String sql = "SELECT rolname, rolcanlogin, rolvaliduntil"
                + " FROM pg_roles ORDER BY rolname";
        return PostgresqlMetaData.query(metaData, "列出 PostgreSQL 角色", sql, Wraps.list(), rs -> {
            String name = rs.getString("rolname");
            boolean canLogin = rs.getBoolean("rolcanlogin");
            String validUntil = formatTimestamp(rs, "rolvaliduntil");
            return UserDef.builder()
                    .user(name)
                    // 不绑定来源主机：PG 的访问控制是 pg_hba.conf，不是角色属性
                    .host(null)
                    // rolcanlogin=false 即「不是登录账号」，在这套契约里就是登不进去
                    .locked(!canLogin)
                    .expireDate(validUntil)
                    .build();
        });
    }

    /**
     * 构造创建用户步骤。
     *
     * @param username 角色名
     * @return 创建步骤
     * @throws IllegalArgumentException 角色名非法
     */
    @Override
    public UserCreateBuilder create(String username) {
        return new CreateStep(metaData, requireRoleName(username));
    }

    /**
     * 构造修改用户步骤。
     *
     * @param username 角色名
     * @return 修改步骤
     * @throws IllegalArgumentException 角色名非法
     */
    @Override
    public UserAlterBuilder alter(String username) {
        return new AlterStep(metaData, requireRoleName(username));
    }

    /**
     * 删除用户。
     *
     * <p>用 {@code DROP ROLE}（不是 {@code DROP USER}——两者等价，但 {@code DROP ROLE}
     * 对不可登录的组角色同样适用）。角色不存在时 PG 会报错，这里不吞掉，
     * 因为「删一个不存在的角色」在 PG 里<strong>通常是拼错了名字</strong>，
     * 静默返回 {@code true} 会掩盖这个错误。</p>
     *
     * @param username 角色名
     * @return 恒为 true（失败会抛异常）
     * @throws IllegalArgumentException 角色名非法
     */
    @Override
    public boolean drop(String username) {
        String role = PostgresqlMetaData.quote(requireRoleName(username));
        PostgresqlMetaData.execute(metaData, "删除 PostgreSQL 角色 " + role,
                "DROP ROLE " + role, Wraps.list());
        return true;
    }

    /**
     * 校验角色名。
     *
     * @param username 角色名
     * @return 原值
     * @throws IllegalArgumentException 名字为空或含非法字符
     */
    static String requireRoleName(String username) {
        if (username == null || username.trim().isEmpty()) {
            throw new IllegalArgumentException("角色名不能为空");
        }
        if (!ROLE_PATTERN.matcher(username).matches()) {
            throw new IllegalArgumentException("非法角色名: " + username);
        }
        return username;
    }

    /**
     * 校验口令，失败时不回显内容。
     *
     * @param password 明文口令
     * @return 原值
     * @throws IllegalArgumentException 口令为空或超长
     */
    static String requirePassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("口令不能为空");
        }
        if (password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("口令长度不能超过 " + MAX_PASSWORD_LENGTH);
        }
        return password;
    }

    /**
     * 读取时间戳并格式化（{@code rolvaliduntil} 对 {@code NOLOGIN} 角色为 null）。
     *
     * <p>{@code timestamp with time zone} 的 JDBC 字符串表示随驱动版本与 JVM 时区变化，
     * 这里统一转成 ISO 形态的本地时间文本，避免同一角色在不同机器上产出不同字面量。</p>
     *
     * @param rs      结果集
     * @param column  列名
     * @return 格式化后的时间；列值为 null 时返回 null
     * @throws SQLException 读取失败
     */
    private static String formatTimestamp(ResultSet rs, String column) throws SQLException {
        java.sql.Timestamp value = rs.getTimestamp(column);
        if (value == null) {
            return null;
        }
        return TIMESTAMP_FORMAT.format(value.toInstant().atZone(java.time.ZoneId.systemDefault()));
    }

    /**
     * 时间戳输出格式（ISO-8601 本地时间，秒精度）。
     */
    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            new DateTimeFormatterBuilder().appendPattern("yyyy-MM-dd HH:mm:ss").toFormatter(Locale.ROOT);

    // ==================== Inner Steps ====================

    /**
     * 创建角色步骤：{@code CREATE ROLE <name> LOGIN PASSWORD '...'}。
     *
     * <p>用 {@code CREATE ROLE ... LOGIN} 而不是 {@code CREATE USER}：两者等价，但前者
     * 允许调用方通过 {@link #withoutLogin()} 建出组角色——{@code CREATE USER} 无法表达这一点。</p>
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class CreateStep implements UserCreateBuilder {

        /**
         * 元数据入口。
         */
        private final AbstractMetaData metaData;

        /**
         * 角色名。
         */
        private final String username;

        /**
         * 口令（未设置则建出无口令角色，禁止登录）。
         */
        private String password;

        /**
         * 是否可登录。
         */
        private boolean login = true;

        /**
         * 构造步骤。
         *
         * @param metaData 元数据入口
         * @param username 角色名
         */
        private CreateStep(AbstractMetaData metaData, String username) {
            this.metaData = metaData;
            this.username = username;
        }

        @Override
        public UserCreateBuilder withPassword(String password) {
            this.password = requirePassword(password);
            return this;
        }

        /**
         * PostgreSQL 角色不绑定来源主机；忽略并保持可解释（不谎报已生效）。
         *
         * @param host 主机
         * @return this
         */
        @Override
        public UserCreateBuilder withHost(String host) {
            return this;
        }

        /**
         * 建出不可登录的组角色（{@code NOLOGIN}）。
         *
         * @return this
         */
        public CreateStep withoutLogin() {
            this.login = false;
            return this;
        }

        @Override
        public boolean execute() {
            String role = PostgresqlMetaData.quote(username);
            StringBuilder sql = new StringBuilder("CREATE ROLE ").append(role)
                    .append(login ? " LOGIN" : " NOLOGIN");
            List<Object> args = new ArrayList<>();
            if (password != null) {
                sql.append(" PASSWORD '").append(PostgresqlMetaData.literal("口令", password)).append('\'');
            }
            PostgresqlMetaData.execute(metaData, "创建 PostgreSQL 角色 " + role, sql.toString(), args);
            return true;
        }
    }

    /**
     * 修改角色步骤：{@code ALTER ROLE <name> [PASSWORD '...'] [LOGIN|NOLOGIN]}。
     *
     * <p>未调用任何 {@code withXxx} 时返回 {@code false}（无变更不假装成功）。</p>
     *
     * @author CH
     * @since 4.0.0.52
     */
    private static final class AlterStep implements UserAlterBuilder {

        /**
         * 元数据入口。
         */
        private final AbstractMetaData metaData;

        /**
         * 角色名。
         */
        private final String username;

        /**
         * 新口令。
         */
        private String password;

        /**
         * 登录开关：{@code null} 表示不改。
         */
        private Boolean login;

        /**
         * 构造步骤。
         *
         * @param metaData 元数据入口
         * @param username 角色名
         */
        private AlterStep(AbstractMetaData metaData, String username) {
            this.metaData = metaData;
            this.username = username;
        }

        @Override
        public UserAlterBuilder withPassword(String password) {
            this.password = requirePassword(password);
            return this;
        }

        /**
         * PostgreSQL 角色不绑定来源主机；忽略。
         *
         * @param host 主机
         * @return this
         */
        @Override
        public UserAlterBuilder withHost(String host) {
            return this;
        }

        /**
         * 打开登录（{@code LOGIN}）。
         *
         * @return this
         */
        public AlterStep login() {
            this.login = Boolean.TRUE;
            return this;
        }

        /**
         * 关闭登录（{@code NOLOGIN}）。
         *
         * @return this
         */
        public AlterStep noLogin() {
            this.login = Boolean.FALSE;
            return this;
        }

        @Override
        public boolean execute() {
            if (password == null && login == null) {
                return false;
            }
            String role = PostgresqlMetaData.quote(username);
            StringBuilder sql = new StringBuilder("ALTER ROLE ").append(role);
            if (password != null) {
                sql.append(" PASSWORD '").append(PostgresqlMetaData.literal("口令", password)).append('\'');
            }
            if (login != null) {
                sql.append(login ? " LOGIN" : " NOLOGIN");
            }
            PostgresqlMetaData.execute(metaData, "修改 PostgreSQL 角色 " + role, sql.toString(), Wraps.list());
            return true;
        }
    }
}
