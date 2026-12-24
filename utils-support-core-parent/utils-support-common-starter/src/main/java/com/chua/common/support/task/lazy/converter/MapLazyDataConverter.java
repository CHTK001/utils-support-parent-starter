package com.chua.common.support.task.lazy.converter;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.lazy.LazyDataConverter;
import com.chua.common.support.task.lazy.LazyStandardData;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Map 数据转换插件（SPI 名 {@code map}）：把 {@code Map} 原始输入转为标准数据。
 *
 * <p>键统一转为字符串，跳过 null 键；值保持原类型，不推断业务语义。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi("map")
public class MapLazyDataConverter implements LazyDataConverter {

    /**
     * 插件名
     */
    private static final String NAME = "map";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean supports(Object raw) {
        return raw instanceof Map<?, ?>;
    }

    @Override
    public List<LazyStandardData> convert(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("map 转换器只接受 Map 输入: " + raw);
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                fields.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return List.of(new LazyStandardData(fields));
    }
}
