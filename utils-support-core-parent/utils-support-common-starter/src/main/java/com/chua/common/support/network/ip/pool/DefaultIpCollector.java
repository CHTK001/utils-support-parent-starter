package com.chua.common.support.network.ip.pool;

import com.chua.common.support.spi.annotations.SpiDefault;
import com.chua.common.support.spi.annotations.Spi;

import java.util.List;

/**
 * 默认 IP 采集器：无来源的空实现。
 *
 * <p>宿主未装配任何真实采集器（代理服务商 API / 静态名单 / 隧道服务等）时，
 * SPI 取用一律回落到本实现：不抛异常、返回空列表，{@link IpPool} 保持空池并按
 * 「无可用 IP」处理。真实采集器实现必须各自用独立 SPI 名注册、不得抢占
 * {@link IpCollector#NONE} 默认名。</p>
 *
 * <p>本实现为 {@code @SpiDefault}，零依赖、无副作用构造（SPI 解析时会急切实例化
 * 默认实现，构造器不得阻塞或访问外部资源）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see IpCollector
 */
@SpiDefault
@Spi(IpCollector.NONE)
public final class DefaultIpCollector implements IpCollector {

    /**
     * 无来源可采集，恒返回空列表。
     *
     * @return 空列表
     */
    @Override
    public List<IpEntry> collect() {
        return List.of();
    }
}
