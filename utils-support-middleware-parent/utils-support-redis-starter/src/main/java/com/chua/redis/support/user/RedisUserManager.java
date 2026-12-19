package com.chua.redis.support.user;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.user.UserInfo;
import com.chua.datasource.support.user.UserManager;
import com.chua.redis.support.client.RedisUri;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.exceptions.JedisDataException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Redis 的 {@link UserManager} 实现（SPI 别名 {@code redis}）：基于 Redis 6+ 的 ACL。
 *
 * <p>映射口径（Redis 与关系库差异较大，按此用即可）：</p>
 * <ul>
 *   <li>{@link #listUsers()} → {@code ACL USERS}；{@link UserInfo#host()} 回填连接串主机
 *       （Redis 用户不绑定来源主机），{@link UserInfo#password()} 恒 null（ACL 不回读口令，不编造）；</li>
 *   <li>{@code withPassword} → 追加 {@code >口令} 规则；{@code withHost} 无对应语义，只记 debug；</li>
 *   <li>{@code withGrant(规则, 库)} → 原样追加 ACL 规则（如 {@code ~app:*}、{@code +@read}、{@code +get}），
 *       第二个参数被忽略（Redis 的库是数字，ACL 不按库授权；需要隔离请用 key 模式）；</li>
 *   <li>{@code withRevoke(规则, 库)} → 追加 {@code -规则}（如 {@code -@read}、{@code -~app:*}）。</li>
 * </ul>
 *
 * <p>连接串由宿主经 {@code getNewExtension("redis", uri)} 传入（见 {@link RedisUri}）；
 * Redis 5 及以前没有 ACL，命令会报错，这里翻译成「需要 Redis 6+」的可读原因。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("redis")
public class RedisUserManager implements UserManager {

    /** 连接目标。 */
    private final RedisUri target;

    /**
     * 构造（连接串）。
     *
     * @param uri 形如 {@code redis://user:pass@host:6379/0}
     */
    public RedisUserManager(String uri) {
        this(RedisUri.of(uri));
    }

    /**
     * 构造（已解析的连接参数）。
     *
     * @param target 连接参数
     */
    public RedisUserManager(RedisUri target) {
        this.target = target;
    }

    @Override
    public String type() {
        return "redis";
    }

    @Override
    public List<UserInfo> listUsers() {
        List<UserInfo> users = new ArrayList<>();
        try (Jedis jedis = connect()) {
            for (String name : jedis.aclUsers()) {
                users.add(new UserInfo(name, target.host(), null));
            }
            return users;
        } catch (JedisDataException e) {
            throw aclRequired(e);
        } catch (RuntimeException e) {
            throw new IllegalStateException("读取 Redis ACL 用户失败（" + target.describe() + "）："
                    + e.getMessage(), e);
        }
    }

    @Override
    public CreateUserStep createUser(String username) {
        requireUsername(username);
        return new CreateUserStepImpl(username);
    }

    @Override
    public DropUserStep dropUser(String username) {
        requireUsername(username);
        return () -> {
            try (Jedis jedis = connect()) {
                long removed = jedis.aclDelUser(username);
                if (removed == 0) {
                    throw new IllegalStateException("Redis 用户不存在: " + username);
                }
            } catch (JedisDataException e) {
                throw aclRequired(e);
            } catch (RuntimeException e) {
                throw new IllegalStateException("删除 Redis 用户 " + username + " 失败：" + e.getMessage(), e);
            }
        };
    }

    @Override
    public AlterUserStep alterUser(String username) {
        requireUsername(username);
        return new AlterUserStepImpl(username);
    }

    /**
     * 用户名必填校验。
     *
     * @param username 用户名
     */
    private static void requireUsername(String username) {
        if (StringUtils.isEmpty(username)) {
            throw new IllegalArgumentException("用户名不能为空");
        }
    }

    /**
     * 建连（调用方负责关闭）。
     *
     * @return 连接
     */
    private Jedis connect() {
        if (target == null) {
            throw new IllegalStateException("未提供 Redis 连接串");
        }
        return target.connect();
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
            return new IllegalStateException("服务端不支持 ACL 命令（需要 Redis 6+）：" + target.describe(), error);
        }
        return new IllegalStateException("Redis ACL 命令失败（" + target.describe() + "）：" + message, error);
    }

    /**
     * 创建用户步骤。
     */
    private final class CreateUserStepImpl implements CreateUserStep {

        /** 用户名。 */
        private final String username;

        /** 口令。 */
        private String password;

        /** ACL 规则。 */
        private final Set<String> rules = new LinkedHashSet<>();

        /**
         * 构造。
         *
         * @param username 用户名
         */
        private CreateUserStepImpl(String username) {
            this.username = username;
        }

        @Override
        public CreateUserStep withPassword(String value) {
            this.password = value;
            return this;
        }

        @Override
        public CreateUserStep withHost(String host) {
            log.debug("[redis-user] 忽略 withHost({})：Redis 用户不绑定来源主机", host);
            return this;
        }

        /**
         * 追加 ACL 规则（Redis 语义：如 {@code ~app:*}、{@code +@read}）。
         *
         * @param rule   规则
         * @param unused 库名，Redis 忽略
         * @return 当前步骤
         */
        public CreateUserStep withRule(String rule, String unused) {
            if (!StringUtils.isEmpty(rule)) {
                rules.add(rule.trim());
            }
            return this;
        }

        @Override
        public void execute() {
            List<String> args = new ArrayList<>();
            args.add("on");
            if (password != null) {
                args.add(">" + password);
            }
            args.addAll(rules);
            try (Jedis jedis = connect()) {
                jedis.aclSetUser(username, args.toArray(new String[0]));
            } catch (JedisDataException e) {
                throw aclRequired(e);
            } catch (RuntimeException e) {
                throw new IllegalStateException("创建 Redis 用户 " + username + " 失败：" + e.getMessage(), e);
            }
        }
    }

    /**
     * 修改用户步骤。
     */
    private final class AlterUserStepImpl implements AlterUserStep {

        /** 用户名。 */
        private final String username;

        /** 口令。 */
        private String password;

        /** 追加的规则（含回收规则，回收用前缀 {@code -} 表达）。 */
        private final Set<String> rules = new LinkedHashSet<>();

        /**
         * 构造。
         *
         * @param username 用户名
         */
        private AlterUserStepImpl(String username) {
            this.username = username;
        }

        @Override
        public AlterUserStep withPassword(String value) {
            this.password = value;
            return this;
        }

        @Override
        public AlterUserStep withHost(String host) {
            log.debug("[redis-user] 忽略 withHost({})：Redis 用户不绑定来源主机", host);
            return this;
        }

        @Override
        public AlterUserStep withGrant(String privilege, String database) {
            if (!StringUtils.isEmpty(privilege)) {
                rules.add(privilege.trim());
            }
            return this;
        }

        @Override
        public AlterUserStep withRevoke(String privilege, String database) {
            if (!StringUtils.isEmpty(privilege)) {
                String rule = privilege.trim();
                rules.add(rule.startsWith("-") ? rule : "-" + rule);
            }
            return this;
        }

        @Override
        public void execute() {
            List<String> args = new ArrayList<>();
            if (password != null) {
                args.add(">" + password);
            }
            args.addAll(rules);
            if (args.isEmpty()) {
                log.info("[redis-user] 用户 {} 无任何变更（未设置口令也未调整 ACL 规则）", username);
                return;
            }
            try (Jedis jedis = connect()) {
                jedis.aclSetUser(username, args.toArray(new String[0]));
            } catch (JedisDataException e) {
                throw aclRequired(e);
            } catch (RuntimeException e) {
                throw new IllegalStateException("修改 Redis 用户 " + username + " 失败：" + e.getMessage(), e);
            }
        }
    }
}
