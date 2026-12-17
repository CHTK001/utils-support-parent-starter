package com.chua.travel.model;

/**
 * 时间窗（毫秒，闭开或全闭由调用方按语义使用；两端为 null 表示不限）。
 *
 * @param from 起点（含），null 不限
 * @param to   终点（不含），null 不限
 * @author CH
 * @since 4.0.0.53
 */
public record TimeRawWindow(Long from, Long to) {

    /**
     * 不限窗口。
     *
     * @return 窗口
     */
    public static TimeRawWindow all() {
        return new TimeRawWindow(null, null);
    }

    /**
     * 构造指定窗口。
     *
     * @param from 起点
     * @param to   终点
     * @return 窗口
     */
    public static TimeRawWindow of(Long from, Long to) {
        return new TimeRawWindow(from, to);
    }

    /**
     * 判断时刻是否落在窗口内。
     *
     * @param timestamp 时刻（毫秒）
     * @return 命中返回 true；窗口为空（两端 null）时恒 true
     */
    public boolean contains(long timestamp) {
        if (from != null && timestamp < from) {
            return false;
        }
        return to == null || timestamp < to;
    }

    /**
     * 是否未设置任何边界。
     *
     * @return 两端皆 null 返回 true
     */
    public boolean unlimited() {
        return from == null && to == null;
    }
}
