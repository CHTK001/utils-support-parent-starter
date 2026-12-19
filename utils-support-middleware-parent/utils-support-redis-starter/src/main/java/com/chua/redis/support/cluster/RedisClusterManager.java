package com.chua.redis.support.cluster;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.cluster.ClusterManager;
import com.chua.redis.support.client.RedisUri;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.args.ClusterFailoverOption;
import redis.clients.jedis.exceptions.JedisDataException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Redis / Valkey 的 {@link ClusterManager} 实现（SPI 别名 {@code redis}，Valkey 由子类换别名）。
 *
 * <p>拓扑：{@code CLUSTER INFO} 判是否开启集群模式，{@code CLUSTER NODES} 逐行解析节点
 * （id / addr / flags / link-state / slots）；未开集群时返回单节点 standalone 拓扑并写明原因，
 * 不是失败。Redis 没有 DDL 任务队列，{@link #tasks()} 恒为空列表。</p>
 *
 * <p>显式操作只开放 {@code failover}（{@code CLUSTER FAILOVER [FORCE|TAKEOVER]}）：这是 Redis 集群
 * 唯一「一次操作、影响拓扑」的常用动作，标记为破坏性；扩槽/迁槽（SETSLOT/SLOTS）属编排级操作，
 * 需要逐步骤校验，不在单命令驱动里做。</p>
 *
 * <p>连接串经 {@code getNewExtension("redis", uri)} 传入（见 {@link RedisUri}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("redis")
public class RedisClusterManager implements ClusterManager {

    /** 动作：主从切换。 */
    public static final String ACTION_FAILOVER = "failover";

    /** 连接目标。 */
    private final RedisUri target;

    /**
     * 构造（连接串）。
     *
     * @param uri 形如 {@code redis://user:pass@host:6379/0}
     */
    public RedisClusterManager(String uri) {
        this(RedisUri.of(uri));
    }

    /**
     * 构造（已解析的连接参数）。
     *
     * @param target 连接参数
     */
    public RedisClusterManager(RedisUri target) {
        this.target = target;
    }

    @Override
    public String type() {
        return "redis";
    }

    @Override
    public Topology topology() {
        try (Jedis jedis = connect()) {
            Map<String, String> info = parseInfo(jedis.clusterInfo());
            boolean enabled = "1".equals(info.get("cluster_enabled"));
            if (!enabled) {
                Map<String, String> attributes = new LinkedHashMap<>();
                attributes.put("clusterState", StringUtils.defaultString(info.get("cluster_state"), ""));
                Node node = new Node(target.host() + ":" + target.port(), "standalone",
                        target.host() + ":" + target.port(), "up", attributes);
                return new Topology("redis", "standalone", List.of(node),
                        "未开启集群模式（cluster_enabled=0），单节点拓扑");
            }
            List<Node> nodes = parseNodes(jedis.clusterNodes());
            return new Topology("redis", "cluster", nodes,
                    "cluster_state=" + StringUtils.defaultString(info.get("cluster_state"), "?")
                            + "，known_nodes=" + StringUtils.defaultString(info.get("cluster_known_nodes"), "?"));
        } catch (JedisDataException e) {
            return Topology.empty(datasetException(e));
        } catch (Exception e) {
            return Topology.empty("连接 Redis 失败（" + target.describe() + "）：" + e.getMessage());
        }
    }

    /**
     * 解析 {@code CLUSTER NODES} 输出。
     *
     * @param raw 原始文本
     * @return 节点列表
     */
    private static List<Node> parseNodes(String raw) {
        List<Node> nodes = new ArrayList<>();
        if (StringUtils.isEmpty(raw)) {
            return nodes;
        }
        for (String line : raw.split("\n")) {
            String text = line.trim();
            if (text.isEmpty()) {
                continue;
            }
            String[] parts = text.split(" ");
            if (parts.length < 8) {
                continue;
            }
            String id = parts[0];
            String address = parts[1];
            String flags = parts[2];
            String linkState = parts[7];
            Map<String, String> attributes = new LinkedHashMap<>();
            attributes.put("flags", flags);
            attributes.put("linkState", linkState);
            attributes.put("masterId", "-".equals(parts[3]) ? "" : parts[3]);
            if (parts.length > 8) {
                attributes.put("slots", String.join(" ", java.util.Arrays.copyOfRange(parts, 8, parts.length)));
            }
            String role = flags.contains("master") ? "master" : (flags.contains("slave") ? "replica" : "node");
            String state = flags.contains("fail") || flags.contains("fail?") ? "fail" : linkState;
            nodes.add(new Node(id, role, address, state, attributes));
        }
        return nodes;
    }

    /**
     * 解析 {@code key:value} 形式的 INFO。
     *
     * @param raw 原始文本
     * @return 键值对
     */
    private static Map<String, String> parseInfo(String raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (StringUtils.isEmpty(raw)) {
            return result;
        }
        for (String line : raw.split("\r?\n")) {
            String text = line.trim();
            int colon = text.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            result.put(text.substring(0, colon).trim(), text.substring(colon + 1).trim());
        }
        return result;
    }

    @Override
    public List<Task> tasks() {
        // Redis 没有 DDL 任务队列：槽迁移/故障转移都是同步命令，执行期间由客户端阻塞等待
        return List.of();
    }

    @Override
    public Map<String, Action> actions() {
        Map<String, Action> actions = new LinkedHashMap<>();
        actions.put(ACTION_FAILOVER, new Action(ACTION_FAILOVER,
                "手动主从切换（CLUSTER FAILOVER）；不带参数要求集群协调，FORCE 不协商，TAKEOVER 强制接管",
                Map.of("option", "FORCE 或 TAKEOVER，留空表示标准切换"), true));
        return actions;
    }

    @Override
    public Result execute(Command command) {
        if (command == null || command.action() == null) {
            return Result.fail("动作不能为空");
        }
        if (!ACTION_FAILOVER.equals(command.action())) {
            return Result.fail("不支持的操作: " + command.action() + "，已支持: " + actions().keySet());
        }
        String option = StringUtils.isEmpty(command.param("option"))
                ? "" : command.param("option").trim().toUpperCase(Locale.ROOT);
        if (!option.isEmpty() && !"FORCE".equals(option) && !"TAKEOVER".equals(option)) {
            return Result.fail("参数 option 只接受 FORCE / TAKEOVER 或留空，收到: " + option);
        }
        try (Jedis jedis = connect()) {
            switch (option) {
                case "" -> jedis.clusterFailover();
                case "FORCE" -> jedis.clusterFailover(ClusterFailoverOption.FORCE);
                default -> jedis.clusterFailover(ClusterFailoverOption.TAKEOVER);
            }
            return Result.ok("已请求主从切换" + (option.isEmpty() ? "" : "（" + option + "）"),
                    Map.of("option", option));
        } catch (JedisDataException e) {
            return Result.fail("主从切换失败：" + datasetException(e));
        } catch (Exception e) {
            return Result.fail("主从切换失败（" + target.describe() + "）：" + e.getMessage());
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
     * 数据命令异常转可读原因。
     *
     * @param error 异常
     * @return 原因
     */
    private String datasetException(JedisDataException error) {
        String message = String.valueOf(error.getMessage());
        if (message.toLowerCase(Locale.ROOT).contains("cluster support disabled")) {
            return "服务端未开启集群模式（cluster-enabled no），单机没有主从切换语义";
        }
        return "Redis 集群命令失败（" + target.describe() + "）：" + message;
    }
}
