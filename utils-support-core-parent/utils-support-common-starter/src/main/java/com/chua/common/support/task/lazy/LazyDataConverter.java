package com.chua.common.support.task.lazy;

import java.util.List;

/**
 * Lazy 数据转换插件契约：把传入的原始数据转成标准数据。
 *
 * <p>典型实现：原始 JSON 字符串 / Map / POJO Bean 转 {@link LazyStandardData}，
 * 供具体设备插件（车闸、门禁等）继续规范化。实现通过
 * {@code ServiceProvider.of(LazyDataConverter.class)} 按 {@link #name()} 取用，
 * 调用方统一走 {@link TaskPortal}，不要直接 new 实现。</p>
 *
 * <p>实现必须同时满足：{@code @Spi} 注解注册扩展名，并登记
 * {@code META-INF/extensions/com.chua.common.support.task.lazy.LazyDataConverter} 索引。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface LazyDataConverter {

    /**
     * 转换器名称（对应 SPI 扩展名）。
     *
     * @return 名称，如 {@code map}/{@code json}/{@code bean}
     */
    String name();

    /**
     * 判断是否支持该原始输入类型（仅用于自动路由与诊断）。
     *
     * @param raw 原始输入
     * @return true 表示可转换
     */
    boolean supports(Object raw);

    /**
     * 把原始输入转换为一条或多条标准数据（数组输入应展开为多条）。
     *
     * @param raw 原始输入
     * @return 标准数据列表（可为空列表，不可返回 null）
     */
    List<LazyStandardData> convert(Object raw);
}
