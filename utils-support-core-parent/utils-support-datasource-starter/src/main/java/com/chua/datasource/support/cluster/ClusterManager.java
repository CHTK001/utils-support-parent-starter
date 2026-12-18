package com.chua.datasource.support.cluster;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据库集群运维的 SPI 契约：只读拓扑/任务查询 + 白名单化的显式操作。
 *
 * <p>为什么是「读 + 命令」两段而不是一堆方法：各产品的集群模型差异极大
 * （TiDB 是 tidb/tikv/pd 三类节点 + DDL 任务队列；MongoDB 是副本集/分片 + 选举），
 * 为每个产品定义一套方法会让契约无限膨胀。这里固定三个读入口，写操作走
 * {@link #execute(Command)}，动作名与参数由实现自述（{@link #actions()}），
 * 调用方先读动作表再执行，未知动作一律拒绝。</p>
 *
 * <h2>实现约定</h2>
 * <ul>
 *   <li>只读入口不得改集群状态；连接失败返回空拓扑/空任务并在 {@code detail} 里写原因，不抛裸异常；</li>
 *   <li>{@link #execute} 只接受 {@link #actions()} 里声明过的动作，参数非法即拒绝，不猜默认值；</li>
 *   <li>报错文案要能自助定位（缺什么权限、哪个节点、哪个任务 ID），不要只说「失败」。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface ClusterManager {

    /**
     * 产品/协议标识（SPI 别名，如 {@code tidb}、{@code mongodb}）。
     *
     * @return 标识
     */
    String type();

    /**
     * 读取集群拓扑（节点与角色）。
     *
     * @return 拓扑，读不到时返回空节点列表且 detail 带原因
     */
    Topology topology();

    /**
     * 读取进行中/最近的集群任务（如 TiDB 的 DDL 任务队列；MongoDB 无此概念返回空表）。
     *
     * @return 任务列表，不提供时返回空列表
     */
    List<Task> tasks();

    /**
     * 本实现支持的显式动作清单（动作名 → 说明与参数）。
     *
     * @return 动作清单，只读实现返回空 Map
     */
    Map<String, Action> actions();

    /**
     * 执行一个显式动作。
     *
     * @param command 动作与参数
     * @return 执行结果；不支持的动作返回 {@code success=false} 并列出已支持动作
     */
    Result execute(Command command);

    /**
     * 集群节点。
     *
     * @param id         节点标识（产品原生 id 或地址）
     * @param role       角色（tidb/tikv/pd/tiflash、primary/secondary/arbiter 等）
     * @param address    地址
     * @param state      状态（up/down/offline 等）
     * @param attributes 其它属性（版本、启动时间等）
     */
    record Node(String id, String role, String address, String state, Map<String, String> attributes) {

        /**
         * 紧凑构造器：属性做不可变拷贝。
         */
        public Node {
            attributes = attributes == null || attributes.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        }
    }

    /**
     * 集群拓扑。
     *
     * @param cluster 集群名（产品自述，可为空）
     * @param mode    模式（standalone / replica-set / sharded-cluster / tidb / 其它）
     * @param nodes   节点列表
     * @param detail  附加说明（如「未识别为集群」的原因）
     */
    record Topology(String cluster, String mode, List<Node> nodes, String detail) {

        /**
         * 紧凑构造器：节点列表做不可变拷贝。
         */
        public Topology {
            nodes = nodes == null ? List.of() : List.copyOf(nodes);
            detail = detail == null ? "" : detail;
        }

        /**
         * 空拓扑。
         *
         * @param detail 原因
         * @return 拓扑
         */
        public static Topology empty(String detail) {
            return new Topology("", "", List.of(), detail);
        }
    }

    /**
     * 集群任务（DDL / 后台作业）。
     *
     * @param id       任务标识
     * @param type     任务类型（如 add index / alter table）
     * @param state    状态
     * @param progress 进度文本（如 50%，不提供时为空串）
     * @param detail   明细（表名、SQL 摘要等）
     */
    record Task(String id, String type, String state, String progress, String detail) {

        /**
         * 紧凑构造器：空值归一为空串。
         */
        public Task {
            type = type == null ? "" : type;
            state = state == null ? "" : state;
            progress = progress == null ? "" : progress;
            detail = detail == null ? "" : detail;
        }
    }

    /**
     * 动作声明。
     *
     * @param name        动作名（如 {@code cancel-ddl}）
     * @param description 说明
     * @param params      参数说明（参数名 → 说明）
     * @param destructive 是否会改变集群状态（true 时调用方须二次确认）
     */
    record Action(String name, String description, Map<String, String> params, boolean destructive) {

        /**
         * 紧凑构造器：参数表做不可变拷贝。
         */
        public Action {
            params = params == null || params.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(params));
        }
    }

    /**
     * 动作请求。
     *
     * @param action 动作名
     * @param params 参数
     */
    record Command(String action, Map<String, String> params) {

        /**
         * 紧凑构造器：参数表做不可变拷贝。
         */
        public Command {
            params = params == null || params.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(params));
        }

        /**
         * 取一个参数。
         *
         * @param name 参数名
         * @return 值，缺失返回 null
         */
        public String param(String name) {
            return params.get(name);
        }
    }

    /**
     * 执行结果。
     *
     * @param success 是否成功
     * @param message 结果说明（失败时必须可自助定位）
     * @param data    附加数据（如影响行数、任务 ID）
     */
    record Result(boolean success, String message, Map<String, Object> data) {

        /**
         * 紧凑构造器：数据表做不可变拷贝。
         */
        public Result {
            message = message == null ? "" : message;
            data = data == null || data.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(data));
        }

        /**
         * 成功。
         *
         * @param message 说明
         * @return 结果
         */
        public static Result ok(String message) {
            return new Result(true, message, Map.of());
        }

        /**
         * 成功并带数据。
         *
         * @param message 说明
         * @param data    数据
         * @return 结果
         */
        public static Result ok(String message, Map<String, Object> data) {
            return new Result(true, message, data);
        }

        /**
         * 失败。
         *
         * @param message 原因
         * @return 结果
         */
        public static Result fail(String message) {
            return new Result(false, message, Map.of());
        }
    }
}
