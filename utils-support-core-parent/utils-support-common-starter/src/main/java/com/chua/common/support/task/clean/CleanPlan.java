package com.chua.common.support.task.clean;

/**
 * 清理预览：某提供方按策略判断「可清理多少」，供页面确认与阈值触发使用。
 *
 * @param provider       提供方名称
 * @param cleanable      可清理条数
 * @param estimatedBytes 预计释放字节数（无法估算时为 0，不伪造）
 * @author CH
 * @since 4.0.0.53
 */
public record CleanPlan(String provider, long cleanable, long estimatedBytes) {

    /**
     * 无需清理。
     *
     * @param provider 提供方名称
     * @return 预览
     */
    public static CleanPlan empty(String provider) {
        return new CleanPlan(provider, 0L, 0L);
    }
}
