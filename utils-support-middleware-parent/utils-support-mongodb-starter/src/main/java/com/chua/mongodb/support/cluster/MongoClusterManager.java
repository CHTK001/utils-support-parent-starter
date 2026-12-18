package com.chua.mongodb.support.cluster;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.cluster.ClusterManager;
import com.chua.datasource.support.middleware.mongodb.MongoManageTarget;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MongoDB 的 {@link ClusterManager} 实现（SPI 别名 {@code mongodb}）。
 *
 * <p>拓扑判定：{@code hello} 返回 {@code msg=isdbgrid} 即 mongos（分片集群），
 * 有 {@code setName} 即副本集（成员明细取 {@code replSetGetStatus}），否则单机。
 * MongoDB 没有 DDL 任务队列，{@link #tasks()} 恒为空列表（不是失败）。</p>
 *
 * <p>显式操作只开放 {@code step-down}（主节点让位）：切主是运维常见动作，
 * 但会引发一次重新选主，因此标记为破坏性动作，由调用方二次确认。</p>
 *
 * <p>连接目标由宿主解析成 {@link MongoManageTarget} 后经构造器传入（无参构造不支持，
 * 需用 {@code ServiceProvider#getNewExtension("mongodb", target)} 取实例）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("mongodb")
public class MongoClusterManager implements ClusterManager {

    /** 动作：主节点让位。 */
    public static final String ACTION_STEP_DOWN = "step-down";

    /** 连接目标。 */
    private final MongoManageTarget target;

    /**
     * 构造。
     *
     * @param target 连接目标
     */
    public MongoClusterManager(MongoManageTarget target) {
        this.target = target;
    }

    @Override
    public String type() {
        return "mongodb";
    }

    @Override
    public Topology topology() {
        if (target == null) {
            return Topology.empty("未提供连接目标");
        }
        try (MongoClient client = MongoClients.create(target.connectionString())) {
            Document hello = client.getDatabase("admin").runCommand(new Document("hello", 1));
            boolean sharded = "isdbgrid".equalsIgnoreCase(hello.getString("msg"));
            String setName = hello.getString("setName");
            String mode = sharded ? "sharded-cluster" : (StringUtils.isEmpty(setName) ? "standalone" : "replica-set");
            List<Node> nodes = new ArrayList<>();
            if (!sharded && !StringUtils.isEmpty(setName)) {
                nodes.addAll(replicaSetNodes(client));
            }
            if (nodes.isEmpty()) {
                String me = hello.getString("me");
                if (!StringUtils.isEmpty(me)) {
                    nodes.add(new Node(me, sharded ? "mongos" : "member", me, "up", Map.of()));
                }
            }
            Object isPrimary = hello.get("isWritablePrimary");
            return new Topology(StringUtils.isEmpty(setName) ? "mongodb" : setName, mode, nodes,
                    sharded ? "经 mongos 连接，成员明细需在分片集群上查 sh.status()" : "");
        } catch (Exception e) {
            return Topology.empty("连接 MongoDB 失败：" + e.getMessage());
        }
    }

    /**
     * 读取副本集成员。
     *
     * @param client 客户端
     * @return 节点列表；非副本集或权限不足时返回空列表
     */
    private List<Node> replicaSetNodes(MongoClient client) {
        List<Node> nodes = new ArrayList<>();
        try {
            Document status = client.getDatabase("admin").runCommand(new Document("replSetGetStatus", 1));
            List<?> members = status.getList("members", Object.class);
            if (members == null) {
                return nodes;
            }
            for (Object member : members) {
                if (!(member instanceof Document doc)) {
                    continue;
                }
                String name = doc.getString("name");
                Map<String, String> attributes = new LinkedHashMap<>();
                attributes.put("health", String.valueOf(doc.get("health")));
                attributes.put("state", safe(doc.getString("stateStr")));
                nodes.add(new Node(name, safe(doc.getString("stateStr")),
                        name, "1".equals(String.valueOf(doc.get("health"))) ? "up" : "down", attributes));
            }
        } catch (Exception e) {
            log.debug("[mongodb-cluster] replSetGetStatus 失败: {}", e.getMessage());
        }
        return nodes;
    }

    @Override
    public List<Task> tasks() {
        // MongoDB 没有 DDL 任务队列：建索引/改集合是同步命令，长任务是索引构建但与客户端的连接绑定
        return List.of();
    }

    @Override
    public Map<String, Action> actions() {
        Map<String, Action> actions = new LinkedHashMap<>();
        actions.put(ACTION_STEP_DOWN, new Action(ACTION_STEP_DOWN,
                "让当前主节点退位，触发一次重新选主",
                Map.of("seconds", "退位后保持从节点身份的秒数（默认 60）"), true));
        return actions;
    }

    @Override
    public Result execute(Command command) {
        if (command == null || command.action() == null) {
            return Result.fail("动作不能为空");
        }
        if (!ACTION_STEP_DOWN.equals(command.action())) {
            return Result.fail("不支持的操作: " + command.action() + "，已支持: " + actions().keySet());
        }
        int seconds = 60;
        String raw = command.param("seconds");
        if (!StringUtils.isEmpty(raw)) {
            try {
                seconds = Integer.parseInt(raw.trim());
            } catch (NumberFormatException e) {
                return Result.fail("参数 seconds 必须是整数");
            }
            if (seconds <= 0 || seconds > 3600) {
                return Result.fail("参数 seconds 必须在 1~3600 之间");
            }
        }
        if (target == null) {
            return Result.fail("未提供连接目标");
        }
        try (MongoClient client = MongoClients.create(target.connectionString())) {
            client.getDatabase("admin").runCommand(new Document("replSetStepDown", seconds));
            return Result.ok("已请求主节点退位 " + seconds + " 秒", Map.of("seconds", seconds));
        } catch (Exception e) {
            return Result.fail("主节点退位失败：" + e.getMessage()
                    + "（常见原因：当前节点不是主节点，或客户端连接立即重连到了原主）");
        }
    }

    /**
     * 空值归一。
     *
     * @param value 值
     * @return 非 null 文本
     */
    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
