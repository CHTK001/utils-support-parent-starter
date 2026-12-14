package com.chua.support.support.spi;

import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.spi.ServiceProvider;

/**
 * Marker 解析契约：决定客户端用哪个 `ScriptMarker` 实现建对象。
 *
 * <p>默认实现走 common 的 `ServiceProvider`（SPI）。Spring 宿主可再提供
 * 一个本契约实现，优先取宿主 Bean（如带额外配置的标记器），避免出现
 * “Spring 里有 Bean、客户端却静默取 SPI”的不一致。</p>
 */
public interface SupportMarkerResolver {

    /**
     * 按登记名解析标记器。
     *
     * @param markerName 登记的 Marker 名
     * @return 标记器，解析不到返回 null（由调用方按失败处理，绝不伪造空对象）
     */
    ScriptMarker resolve(String markerName);

    /**
     * 默认 SPI 解析器。
     *
     * @return SPI 解析器
     */
    static SupportMarkerResolver spi() {
        return name -> ServiceProvider.of(ScriptMarker.class).getExtension(name);
    }
}
