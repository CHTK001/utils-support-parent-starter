package com.chua.support.support.client;

/**
 * 单对象客户端状态快照：运维与管理端点只读它，不直接窥探 Holder 内部。
 *
 * @param objectId          对象标识
 * @param markerName        登记的 Marker 名
 * @param currentVersion    当前已换入版本，未建对象为 0
 * @param instancePresent   是否已有实例
 * @param consecutiveFailures 连续拉取失败次数，成功或未变更后清零
 * @param lastSuccessAt     最后一次成功拉取时刻（毫秒），未成功为 0
 * @param lastFailureAt     最后一次失败时刻（毫秒），未失败为 0
 * @param lastError         最后一次失败原因（可读文案），无为 null
 * @param nextRetryAt       下一次定时重试预计时刻（毫秒），未启动调度为 0
 */
public record SupportObjectStatus(
        String objectId,
        String markerName,
        long currentVersion,
        boolean instancePresent,
        int consecutiveFailures,
        long lastSuccessAt,
        long lastFailureAt,
        String lastError,
        long nextRetryAt
) {

    /** 初始空状态：版本 0、无实例、无失败记录。 */
    public static SupportObjectStatus empty(String objectId, String markerName) {
        return new SupportObjectStatus(objectId == null ? "" : objectId.trim(),
                markerName == null || markerName.isBlank() ? "dynamic" : markerName.trim(),
                0, false, 0, 0, 0, null, 0);
    }

    /** 成功或未变更后清零失败计数并更新成功时间。 */
    public SupportObjectStatus onSuccess(long nowMillis, long version, boolean present, long nextRetry) {
        return new SupportObjectStatus(objectId, markerName, version, present, 0, nowMillis, lastFailureAt, null, nextRetry);
    }

    /** 失败后累加连续失败并保留最后错误。 */
    public SupportObjectStatus onFailure(long nowMillis, long version, boolean present, String error, long nextRetry) {
        return new SupportObjectStatus(objectId, markerName, version, present,
                Math.addExact(consecutiveFailures, 1), lastSuccessAt, nowMillis, error, nextRetry);
    }
}
