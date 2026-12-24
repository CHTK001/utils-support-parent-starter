package com.chua.common.support.task.lazy;

import java.util.List;

/**
 * Lazy 事件插件契约：设备/事件领域插件，把标准数据规范化为带 id、事件与幂等键的标准记录。
 *
 * <p>典型插件：车闸 {@code barrier-gate}、门禁 {@code access-control}。插件决定
 * {@code id}（业务对象标识）、{@code event}（标准化事件名）、幂等键与排序时间戳，
 * 对无法识别的数据返回空列表或抛出可读异常（由任务计入 failed 并跳过）。</p>
 *
 * <p>实现必须同时满足：{@code @Spi} 注解注册扩展名，并登记
 * {@code META-INF/extensions/com.chua.common.support.task.lazy.LazyEventPlugin} 索引。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface LazyEventPlugin {

    /**
     * 事件插件名称（对应 SPI 扩展名）。
     *
     * @return 名称，如 {@code barrier-gate}/{@code access-control}
     */
    String name();

    /**
     * 判断本插件是否处理该标准数据（自动路由时使用）。
     *
     * @param data 标准数据
     * @return true 表示可处理
     */
    boolean supports(LazyStandardData data);

    /**
     * 把标准数据规范化为一条或多条标准记录。
     *
     * @param data    标准数据
     * @param context 任务上下文（任务标识、时间兜底等）
     * @return 标准记录列表（可为空列表，不可返回 null）
     */
    List<LazyRecord> normalize(LazyStandardData data, LazyTaskContext context);
}
