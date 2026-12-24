package com.chua.common.support.task.lazy.converter;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.lazy.LazyDataConverter;
import com.chua.common.support.task.lazy.LazyStandardData;
import com.chua.common.support.utils.BeanUtils;

import java.util.List;
import java.util.Map;

/**
 * Bean 数据转换插件（SPI 名 {@code bean}）：把 POJO 对象转为标准数据（字段名 → 字段值）。
 *
 * <p>不支持 Map、文本/字节数组与 JDK 基础类型；这些输入分别由 {@code map}/{@code json}
 * 转换器处理。适用于 webhook 已反序列化好的推送模型（如车闸/门禁推送条目）。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi("bean")
public class BeanLazyDataConverter implements LazyDataConverter {

    /**
     * 插件名
     */
    private static final String NAME = "bean";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean supports(Object raw) {
        if (raw == null) {
            return false;
        }
        if (raw instanceof Map<?, ?> || raw instanceof CharSequence
                || raw instanceof char[] || raw instanceof byte[]) {
            return false;
        }
        Class<?> type = raw.getClass();
        if (type.isPrimitive() || type.isEnum() || Number.class.isAssignableFrom(type)
                || Boolean.class == type || Character.class == type) {
            return false;
        }
        String pkg = type.getPackageName();
        return !(pkg.startsWith("java.") || pkg.startsWith("javax.") || pkg.startsWith("jdk."));
    }

    @Override
    public List<LazyStandardData> convert(Object raw) {
        if (raw == null) {
            throw new IllegalArgumentException("bean 输入为空");
        }
        Map<String, Object> fields = BeanUtils.objectToMap(raw);
        return List.of(new LazyStandardData(fields));
    }
}
