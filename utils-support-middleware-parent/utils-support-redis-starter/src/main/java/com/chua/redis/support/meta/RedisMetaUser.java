package com.chua.redis.support.meta;

import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.UserAlterBuilder;
import com.chua.common.support.lang.datasource.meta.UserCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.UserDef;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.exceptions.JedisDataException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Redis ACL 的 {@link MetaUser} 适配器（Redis 6+ {@code ACL} 命令）。
 *
 * <p><b>为什么需要适配器</b>：Redis 早就有 {@code UserManager}（SPI 别名 {@code redis}，
 * 走 {@code ACL USERS/SETUSER/DELUSER}），但那是「步骤式」契约；而 {@link MetaUser} 是
 * 「链式 builder + {@link UserDef}」。两套契约不同，门户 {@code engine.meta().user()}
 * 拿不到 Redis 的用户能力——本类把 ACL 语义映射到 {@link MetaUser}，
 * 让 Redis / Valkey 走进同一个门户。</p>
 *
 * <p><b>连接从哪来（关键设计取舍）</b>：{@code RedisEngine} 只持有
 * {@code EngineDataSource<JedisPool>}，且 {@code SimpleRedisDataSource#url()} 恒返回
 * {@code null}——引擎<strong>不保留连接串</strong>。因此本适配器直接复用引擎已建好的
 * {@link JedisPool}（{@code RedisEngine#getPoolPublic(String)}），不再自己解析 URI 另开连接：
 * 既省掉一份连接池，也避免「引擎连 A、用户管理连 B」的不一致。取不到池时给出可读原因，
 * 不猜默认地址（{@code localhost:6379} 会在生产上静默连错实例）。</p>
 *
 * <p><b>语义映射（Redis 与关系库差异大，按此用）</b></p>
 * <ul>
 *   <li>{@link #list()} → {@code ACL USERS}。{@link UserDef#getHost()} 留空
 *       （Redis 用户不绑定来源主机）；认证插件 / 过期时间 / 口令修改时间在 ACL 里没有对应概念，
 *       一律留 {@code null}，不编造。</li>
 *   <li>{@code create(...).withPassword()} → {@code ACL SETUSER <u> on &gt;pass}
 *       （{@code on} 必须有：Redis 6 新建用户默认 off，漏了会建出登录不了的用户）</li>
 *   <li>{@code alter(...).withPassword()} → {@code ACL SETUSER <u> &gt;newpass} 为**追加**语义，
 *       旧口令不会被清除；要彻底换口令需先 {@code resetpass}（破坏性，不隐式做）</li>
 *   <li>{@link #drop(String)} → {@code ACL DELUSER}，用户不存在返回 {@code false} 而非抛异常</li>
 *   <li>{@code withHost(...)}：Redis 无此概念，忽略并记 debug（与 {@code RedisUserManager} 同口径）</li>
 * </ul>
 *
 * <p><b>错误语义</b>：Redis 5 及以前没有 ACL，命令回 unknown command 时翻译成
 * 「需要 Redis 6+」的可读原因，而不是把驱动的原始报文丢给调用方。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
public class RedisMetaUser implements MetaUser {

    /**
     * 连接池来源（延迟取用：引擎可能在 meta() 之后才注册数据源）。
     */
    private final Supplier<JedisPool> poolSupplier;

    /**
     * 连接目标描述（脱敏，用于错误文案）。
     */
    private final Supplier<String> describeSupplier;

    /**
     * 构造适配器（复用引擎连接池）。
     *
     * @param poolSupplier    连接池供给，不允许为 null
     * @param describeSupplier 脱敏描述供给（如 {@code redis://host:6379/0}），可为 null
     */
    public RedisMetaUser(Supplier<JedisPool> poolSupplier, Supplier<String> describeSupplier) {
        if (poolSupplier == null) {
            throw new IllegalArgumentException("Redis 用户管理需要连接池供给，不能为 null");
        }
        this.poolSupplier = poolSupplier;
        this.describeSupplier = describeSupplier != null ? describeSupplier : () -> "redis";
    }

    /**
     * 构造适配器（直接给定连接池）。
     *
     * @param pool     连接池
     * @param describe 脱敏描述
     */
    public RedisMetaUser(JedisPool pool, String describe) {
        this(() -> pool, () -> describe == null ? "redis" : describe);
    }

    @Override
    public List<UserDef> list() {
        List<UserDef> users = new ArrayList<>();
        try (Jedis jedis = borrow()) {
            for (String name : jedis.aclUsers()) {
                // host 留空：Redis 用户不绑定来源主机，填连接目标会误导使用者以为是限制项
                users.add(UserDef.builder().user(name).build());
            }
        } catch (JedisDataException e) {
            throw aclRequired(e);
        } catch (RuntimeException e) {
            throw new IllegalStateException("读取 Redis ACL 用户失败（" + describe() + "）："
                    + e.getMessage(), e);
        }
        return users;
    }

    @Override
    public UserCreateBuilder create(String username) {
        requireUsername(username);
        return new RedisUserCreateBuilder(username);
    }

    @Override
    public UserAlterBuilder alter(String username) {
        requireUsername(username);
        return new RedisUserAlterBuilder(username);
    }

    /**
     * 删除用户。
     *
     * <p>用户不存在返回 {@code false}（幂等语义），而不是抛异常——与 {@code MetaUser} 契约
     * 「返回是否删除成功」一致。</p>
     *
     * @param username 用户名
     * @return true 表示确实删掉了一个用户
     */
    @Override
    public boolean drop(String username) {
        requireUsername(username);
        try (Jedis jedis = borrow()) {
            return jedis.aclDelUser(username) > 0;
        } catch (JedisDataException e) {
            throw aclRequired(e);
        } catch (RuntimeException e) {
            throw new IllegalStateException("删除 Redis 用户 " + username + " 失败："
                    + e.getMessage(), e);
        }
    }

    /**
     * 从连接池借一条连接（调用方负责关闭，try-with-resources 归还）。
     *
     * @return 连接
     * @throws IllegalStateException 连接池不可用
     */
    private Jedis borrow() {
        JedisPool pool = poolSupplier.get();
        if (pool == null) {
            throw new IllegalStateException("Redis 用户管理不可用：引擎未注册可用连接池（" + describe() + "）");
        }
        return pool.getResource();
    }

    /**
     * 脱敏描述。
     *
     * @return 描述文本
     */
    private String describe() {
        String text = describeSupplier.get();
        return StringUtils.isBlank(text) ? "redis" : text;
    }

    /**
     * 用户名必填校验。
     *
     * <p>用 {@code isBlank} 而不是 {@code isEmpty}：{@code "  "} 不是空串，但把它当用户名发到
     * {@code ACL SETUSER} 会建出一个带前导空格的用户，之后在 {@code ACL USERS} 列表里
     * 无法用常规输入匹配到——属静默错误。空白一律视为未填。</p>
     *
     * @param username 用户名
     * @throws IllegalArgumentException 用户名为 null、空串或纯空白
     */
    private static void requireUsername(String username) {
        if (StringUtils.isBlank(username)) {
            throw new IllegalArgumentException("用户名不能为空");
        }
    }

    /**
     * 把「未知命令」翻译成「需要 Redis 6+（ACL）」。
     *
     * @param error 原始异常
     * @return 可读异常
     */
    private IllegalStateException aclRequired(JedisDataException error) {
        String message = String.valueOf(error.getMessage());
        if (message.toLowerCase(java.util.Locale.ROOT).contains("unknown command")) {
            return new IllegalStateException("服务端不支持 ACL 命令（需要 Redis 6+）：" + describe(), error);
        }
        return new IllegalStateException("Redis ACL 命令失败（" + describe() + "）：" + message, error);
    }

    /**
     * 创建用户构建器：{@code ACL SETUSER <u> on [>pass]}。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private final class RedisUserCreateBuilder implements UserCreateBuilder {

        /**
         * 用户名。
         */
        private final String username;

        /**
         * 口令（未设置则建出无口令用户）。
         */
        private String password;

        /**
         * 构造构建器。
         *
         * @param username 用户名
         */
        private RedisUserCreateBuilder(String username) {
            this.username = username;
        }

        @Override
        public UserCreateBuilder withPassword(String password) {
            this.password = password;
            return this;
        }

        /**
         * 忽略来源主机：Redis 用户不绑定主机（与 {@code RedisUserManager} 同口径）。
         *
         * @param host 主机
         * @return this
         */
        @Override
        public UserCreateBuilder withHost(String host) {
            log.debug("[redis-meta-user] 忽略 withHost({})：Redis 用户不绑定来源主机", host);
            return this;
        }

        @Override
        public boolean execute() {
            List<String> args = new ArrayList<>();
            // on 必须有：Redis 6 新建用户默认 off，不显式开启会建出一个登录不了的用户
            args.add("on");
            if (!StringUtils.isEmpty(password)) {
                args.add(">" + password);
            }
            try (Jedis jedis = borrow()) {
                jedis.aclSetUser(username, args.toArray(new String[0]));
                return true;
            } catch (JedisDataException e) {
                throw aclRequired(e);
            } catch (RuntimeException e) {
                throw new IllegalStateException("创建 Redis 用户 " + username + " 失败："
                        + e.getMessage(), e);
            }
        }
    }

    /**
     * 修改用户构建器：{@code ACL SETUSER <u> [>pass]}。
     *
     * @author CH
     * @since 4.0.0.52
     */
    private final class RedisUserAlterBuilder implements UserAlterBuilder {

        /**
         * 用户名。
         */
        private final String username;

        /**
         * 新口令。
         */
        private String password;

        /**
         * 构造构建器。
         *
         * @param username 用户名
         */
        private RedisUserAlterBuilder(String username) {
            this.username = username;
        }

        @Override
        public UserAlterBuilder withPassword(String password) {
            this.password = password;
            return this;
        }

        /**
         * 忽略来源主机：Redis 用户不绑定主机。
         *
         * @param host 主机
         * @return this
         */
        @Override
        public UserAlterBuilder withHost(String host) {
            log.debug("[redis-meta-user] 忽略 withHost({})：Redis 用户不绑定来源主机", host);
            return this;
        }

        @Override
        public boolean execute() {
            if (StringUtils.isEmpty(password)) {
                // 无任何变更时明确回报 false，不假装成功
                return false;
            }
            try (Jedis jedis = borrow()) {
                jedis.aclSetUser(username, new String[]{">" + password});
                return true;
            } catch (JedisDataException e) {
                throw aclRequired(e);
            } catch (RuntimeException e) {
                throw new IllegalStateException("修改 Redis 用户 " + username + " 失败："
                        + e.getMessage(), e);
            }
        }
    }
}
