package com.chua.asynctask.spi;

/**
 * 任务执行结果。
 *
 * @param success 是否成功
 * @param message 结果说明（失败时为原因，落库截断展示）
 * @param payload 业务负载（JSON 文本或任意文本，可为空）
 * @since 4.0.0.51
 * @author CH
 */
public record TaskResult(boolean success, String message, String payload) {

    /**
     * 成功结果（无负载）。
     *
     * @return 结果
     */
    public static TaskResult ok() {
        return new TaskResult(true, null, null);
    }

    /**
     * 成功结果。
     *
     * @param payload 负载
     * @return 结果
     */
    public static TaskResult ok(String payload) {
        return new TaskResult(true, null, payload);
    }

    /**
     * 成功结果。
     *
     * @param message 说明
     * @param payload 负载
     * @return 结果
     */
    public static TaskResult ok(String message, String payload) {
        return new TaskResult(true, message, payload);
    }

    /**
     * 失败结果。
     *
     * @param message 失败原因
     * @return 结果
     */
    public static TaskResult failed(String message) {
        return new TaskResult(false, message, null);
    }
}
