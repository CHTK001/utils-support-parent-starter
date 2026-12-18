package com.chua.mongodb.support.user;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.middleware.mongodb.MongoManageTarget;
import com.chua.datasource.support.user.UserInfo;
import com.chua.datasource.support.user.UserManager;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MongoDB 的 {@link UserManager} 实现（SPI 别名 {@code mongodb}）。
 *
 * <p>MongoDB 的用户是<b>按库</b>定义的（{@code admin} 库的用户是全局运维账号），因此本实现把
 * 连接目标里的库当作操作域：{@code usersInfo} / {@code createUser} / {@code dropUser} 都在该库执行。
 * {@link UserInfo#host()} 回填的是库名（MongoDB 没有 MySQL 那种「用户名@主机」概念），
 * {@link UserInfo#password()} 恒为 null——MongoDB 从不返回口令，这里不编造。</p>
 *
 * <p>{@code withHost} 在 MongoDB 下没有对应语义（无来源主机白名单），调用它只记录 debug 日志，
 * 不静默改写角色；角色走 {@code withGrant(角色名, 库名)}，MongoDB 的角色如 {@code read}、
 * {@code readWrite}、{@code dbAdmin}。</p>
 *
 * <p>连接目标由宿主解析成 {@link MongoManageTarget} 后经构造器传入（无参构造不支持，
 * 需用 {@code ServiceProvider#getNewExtension("mongodb", target)} 取实例）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("mongodb")
public class MongoUserManager implements UserManager {

    /** 新建用户的默认角色（仅限目标库）。 */
    private static final String DEFAULT_ROLE = "readWrite";

    /** 连接目标。 */
    private final MongoManageTarget target;

    /**
     * 构造。
     *
     * @param target 连接目标
     */
    public MongoUserManager(MongoManageTarget target) {
        this.target = target;
    }

    @Override
    public String type() {
        return "mongodb";
    }

    @Override
    public List<UserInfo> listUsers() {
        List<UserInfo> users = new ArrayList<>();
        String database = database();
        try (MongoClient client = client()) {
            Document result = client.getDatabase(database).runCommand(new Document("usersInfo", 1));
            List<?> items = result.getList("users", Object.class);
            if (items == null) {
                return users;
            }
            for (Object item : items) {
                if (item instanceof Document doc) {
                    users.add(new UserInfo(doc.getString("user"), database, null));
                }
            }
            return users;
        } catch (Exception e) {
            throw new IllegalStateException("读取 MongoDB 用户失败（库 " + database + "）：" + e.getMessage(), e);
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
            String database = database();
            try (MongoClient client = client()) {
                client.getDatabase(database).runCommand(new Document("dropUser", username));
            } catch (Exception e) {
                throw new IllegalStateException("删除 MongoDB 用户 " + username + " 失败：" + e.getMessage(), e);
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
     * 操作域库名。
     *
     * @return 库名
     */
    private String database() {
        if (target == null) {
            throw new IllegalStateException("未提供连接目标");
        }
        return target.effectiveDatabase();
    }

    /**
     * 建客户端。
     *
     * @return 客户端（调用方负责关闭）
     */
    private MongoClient client() {
        if (target == null) {
            throw new IllegalStateException("未提供连接目标");
        }
        return MongoClients.create(target.connectionString());
    }

    /**
     * 角色文档。
     *
     * @param role     角色名
     * @param database 库名
     * @return 角色文档
     */
    private static Document role(String role, String database) {
        return new Document("role", role).append("db", database);
    }

    /**
     * 创建用户步骤。
     */
    private final class CreateUserStepImpl implements CreateUserStep {

        /** 用户名。 */
        private final String username;

        /** 口令。 */
        private String password;

        /** 角色集合（角色名@库）。 */
        private final Set<String> roles = new LinkedHashSet<>();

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
            // MongoDB 没有「用户名@主机」模型：来源主机限制由副本集/网络策略负责
            log.debug("[mongodb-user] 忽略 withHost({})：MongoDB 用户不绑定来源主机", host);
            return this;
        }

        @Override
        public void execute() {
            String database = database();
            Document command = new Document("createUser", username);
            if (password != null) {
                command.append("pwd", password);
            }
            List<Document> roleDocs = new ArrayList<>();
            if (roles.isEmpty()) {
                roleDocs.add(role(DEFAULT_ROLE, database));
            } else {
                for (String item : roles) {
                    int at = item.lastIndexOf('@');
                    roleDocs.add(role(at > 0 ? item.substring(0, at) : item,
                            at > 0 ? item.substring(at + 1) : database));
                }
            }
            command.append("roles", roleDocs);
            try (MongoClient client = client()) {
                client.getDatabase(database).runCommand(command);
            } catch (Exception e) {
                throw new IllegalStateException("创建 MongoDB 用户 " + username + " 失败：" + e.getMessage(), e);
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

        /** 待授予角色。 */
        private final Set<String> grants = new LinkedHashSet<>();

        /** 待回收角色。 */
        private final Set<String> revokes = new LinkedHashSet<>();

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
            log.debug("[mongodb-user] 忽略 withHost({})：MongoDB 用户不绑定来源主机", host);
            return this;
        }

        @Override
        public AlterUserStep withGrant(String privilege, String database) {
            grants.add(privilege + "@" + (StringUtils.isEmpty(database) ? database() : database));
            return this;
        }

        @Override
        public AlterUserStep withRevoke(String privilege, String database) {
            revokes.add(privilege + "@" + (StringUtils.isEmpty(database) ? database() : database));
            return this;
        }

        @Override
        public void execute() {
            String database = database();
            try (MongoClient client = client()) {
                if (password != null) {
                    client.getDatabase(database).runCommand(
                            new Document("updateUser", username).append("pwd", password));
                }
                if (!grants.isEmpty()) {
                    client.getDatabase(database).runCommand(new Document("grantRolesToUser", username)
                            .append("roles", roleDocs(grants, database)));
                }
                if (!revokes.isEmpty()) {
                    client.getDatabase(database).runCommand(new Document("revokeRolesFromUser", username)
                            .append("roles", roleDocs(revokes, database)));
                }
                if (password == null && grants.isEmpty() && revokes.isEmpty()) {
                    log.info("[mongodb-user] 用户 {} 无任何变更（未设置口令也未调整角色）", username);
                }
            } catch (Exception e) {
                throw new IllegalStateException("修改 MongoDB 用户 " + username + " 失败：" + e.getMessage(), e);
            }
        }

        /**
         * 角色项转文档。
         *
         * @param items    角色项（角色@库）
         * @param fallback 缺省库
         * @return 角色文档列表
         */
        private List<Document> roleDocs(Set<String> items, String fallback) {
            List<Document> docs = new ArrayList<>(items.size());
            for (String item : items) {
                int at = item.lastIndexOf('@');
                docs.add(role(at > 0 ? item.substring(0, at) : item, at > 0 ? item.substring(at + 1) : fallback));
            }
            return docs;
        }
    }

    /**
     * 供宿主展示的角色摘要（MongoDB 的角色挂在用户上，没有独立权限台账）。
     *
     * @return 角色说明
     */
    public Map<String, String> roleHints() {
        return Map.of(
                "read", "只读",
                "readWrite", "读写",
                "dbAdmin", "库管理",
                "userAdmin", "用户管理",
                "clusterAdmin", "集群管理（admin 库）");
    }
}
