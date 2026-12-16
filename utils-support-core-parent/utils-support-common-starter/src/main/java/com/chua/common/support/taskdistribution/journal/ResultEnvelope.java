package com.chua.common.support.taskdistribution.journal;

import com.chua.common.support.lang.json.Json;

import java.util.Map;

/**
 * 待写回结果（工作端 → 派发节点）。
 *
 * <p>工作端执行完成后先落本地流水（{@link ResultJournal}），再由
 * {@link ResultWriteBack} 重试写回派发节点；写回成功后删除该条流水。</p>
 *
 * @param taskId       任务标识
 * @param sourceNodeId 派发节点标识
 * @param sourceUrl    派发节点地址（{@code http(s)://host:port}）
 * @param resultJson   结果 JSON（{@code TaskResult} 序列化）
 * @param createdAt    首次落盘时间（毫秒）
 * @param attempts     已尝试次数
 * @param nextAttemptAt 下次可尝试时间（毫秒），用于退避
 * @author CH
 * @since 4.0.0.51
 */
public record ResultEnvelope(
        String taskId,
        String sourceNodeId,
        String sourceUrl,
        String resultJson,
        long createdAt,
        int attempts,
        long nextAttemptAt) {

    /**
     * 紧凑构造器：校验必填项。
     */
    public ResultEnvelope {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId 不能为空");
        }
        if (sourceUrl == null || sourceUrl.isBlank()) {
            throw new IllegalArgumentException("sourceUrl 不能为空");
        }
    }

    /**
     * 新建待写回条目。
     *
     * @param taskId       任务标识
     * @param sourceNodeId 派发节点标识
     * @param sourceUrl    派发节点地址
     * @param resultJson   结果 JSON
     * @return 条目
     */
    public static ResultEnvelope create(String taskId, String sourceNodeId, String sourceUrl, String resultJson) {
        long now = System.currentTimeMillis();
        return new ResultEnvelope(taskId, sourceNodeId, sourceUrl, resultJson, now, 0, now);
    }

    /**
     * 记录一次失败并计算下次退避时间。
     *
     * @param baseMillis 基础退避毫秒
     * @param maxMillis  最大退避毫秒
     * @return 新条目
     */
    public ResultEnvelope failed(long baseMillis, long maxMillis) {
        int nextAttempts = attempts + 1;
        long delay = Math.min(maxMillis, baseMillis * (1L << Math.min(nextAttempts - 1, 10)));
        return new ResultEnvelope(taskId, sourceNodeId, sourceUrl, resultJson, createdAt, nextAttempts,
                System.currentTimeMillis() + delay);
    }

    /**
     * 序列化为 JSON。
     *
     * @return JSON 文本
     */
    public String toJson() {
        return Json.toJson(Map.of(
                "taskId", taskId,
                "sourceNodeId", sourceNodeId == null ? "" : sourceNodeId,
                "sourceUrl", sourceUrl,
                "resultJson", resultJson == null ? "" : resultJson,
                "createdAt", createdAt,
                "attempts", attempts,
                "nextAttemptAt", nextAttemptAt));
    }

    /**
     * 从 JSON 反序列化。
     *
     * @param json JSON 文本
     * @return 条目，非法内容抛 IllegalArgumentException
     */
    @SuppressWarnings("unchecked")
    public static ResultEnvelope fromJson(String json) {
        Map<String, Object> map = Json.fromJson(json, Map.class);
        if (map == null) {
            throw new IllegalArgumentException("结果流水不是合法 JSON");
        }
        return new ResultEnvelope(
                String.valueOf(map.get("taskId")),
                map.get("sourceNodeId") == null ? null : String.valueOf(map.get("sourceNodeId")),
                String.valueOf(map.get("sourceUrl")),
                map.get("resultJson") == null ? null : String.valueOf(map.get("resultJson")),
                longOf(map.get("createdAt")),
                (int) longOf(map.get("attempts")),
                longOf(map.get("nextAttemptAt")));
    }

    /**
     * 取长整型值。
     *
     * @param value 原值
     * @return 长整型，缺省 0
     */
    private static long longOf(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return 0L;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
