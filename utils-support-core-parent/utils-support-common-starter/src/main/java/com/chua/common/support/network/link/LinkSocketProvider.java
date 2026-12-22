package com.chua.common.support.network.link;

import com.chua.common.support.nativeapi.NativeService;

import java.io.IOException;

/**
 * {@link LinkSocket} 的原生实现提供者 SPI。
 *
 * <p>实现由 {@code utils-support-native-link} 提供，使用
 * {@code @Spi("native")} 并登记到
 * {@code META-INF/extensions/com.chua.common.support.network.link.LinkSocketProvider}。
 * 门户 {@link LinkSocket#open(LinkSocketOptions)} 通过
 * {@link com.chua.common.support.nativeapi.NativeServices#get(Class)} 查找可用实现；实现缺失或
 * {@link #available()} 为 {@code false} 时门户明确抛出可读 {@link IOException}，不伪造能力。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface LinkSocketProvider extends NativeService {

    /**
     * 当前平台的原生实现是否可用。
     *
     * @return 原生库已加载且平台受支持时返回 {@code true}
     */
    @Override
    boolean available();

    /**
     * 打开一个链路层原始帧 socket。
     *
     * @param options 打开参数
     * @return 已打开的 socket
     * @throws IOException 平台不支持、原生库未加载、网卡不存在、权限不足或系统调用失败
     */
    LinkSocket open(LinkSocketOptions options) throws IOException;
}
