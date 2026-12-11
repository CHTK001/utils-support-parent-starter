package com.chua.asynctask.dispatch;

import com.chua.common.support.taskdistribution.node.NodeTable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 路由客户端：按请求目标在「本机」与「远端」之间二选一。
 *
 * <p>规则只有一条：能解析到非本机的在线节点就走远端，否则走本机。
 * 不把「远端不可用」静默降级成本机执行——那样会让调用方以为任务跑在别的节点上。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class RoutingTaskDispatchClient implements TaskDispatchClient {

    /**
     * 本机客户端
     */
    private final LocalTaskDispatchClient local;

    /**
     * 远端客户端
     */
    private final HttpTaskDispatchClient remote;

    /**
     * 任务 → 实际提交客户端
     */
    private final Map<String, TaskDispatchClient> owners = new ConcurrentHashMap<>();

    /**
     * 构造。
     *
     * @param local 本机客户端
     * @param remote 远端客户端
     * @param nodeTable 节点注册表（保留给诊断与未来扩展）
     */
    public RoutingTaskDispatchClient(LocalTaskDispatchClient local, HttpTaskDispatchClient remote,
                                     NodeTable nodeTable) {
        this.local = local;
        this.remote = remote;
    }

    /**
     * 提交任务。
     *
     * @param request 派发请求
     * @return 任务标识
     */
    @Override
    public String submit(TaskDispatchRequest request) {
        TaskDispatchClient target = remote != null && remote.canHandle(request) ? remote : local;
        String taskId = target.submit(request);
        owners.put(taskId, target);
        return taskId;
    }

    /**
     * 查询任务状态。
     *
     * @param taskId 任务标识
     * @return 快照
     */
    @Override
    public TaskDispatchResult status(String taskId) {
        TaskDispatchClient target = owners.getOrDefault(taskId, local);
        TaskDispatchResult result = target.status(taskId);
        if (result != null && result.terminal()) {
            owners.remove(taskId);
        }
        return result;
    }

    /**
     * 取消任务。
     *
     * @param taskId 任务标识
     * @return 已受理返回 true
     */
    @Override
    public boolean cancel(String taskId) {
        TaskDispatchClient target = owners.getOrDefault(taskId, local);
        boolean cancelled = target.cancel(taskId);
        if (cancelled) {
            owners.remove(taskId);
        }
        return cancelled;
    }

    /**
     * 释放远端客户端（本机客户端与宿主共享，不关闭）。
     */
    @Override
    public void close() {
        owners.clear();
        if (remote != null) {
            remote.close();
        }
    }
}
