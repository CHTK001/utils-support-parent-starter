package com.chua.link.support;

import com.chua.common.support.network.link.LinkAddress;
import com.chua.common.support.network.link.LinkEtherType;
import com.chua.common.support.network.link.LinkFrame;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * WoL（Wake-on-LAN）magic packet 构造门户。
 *
 * <p>纯发送、无接收：magic packet = 6 字节 FF + 16 次目标 MAC，目的 MAC 为广播，
 * EtherType 通常为 {@code 0x0842}。构造后交给 {@link com.chua.common.support.network.link.LinkSocket}
 * 发送即可，本类不直接持有 socket。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class Wol {

    /**
     * WoL EtherType
     */
    public static final int ETHERTYPE = 0x0842;
    /**
     * magic packet 中 MAC 重复次数
     */
    public static final int REPEAT = 16;

    Wol() {
    }

    /**
     * 构造 magic packet 载荷。
     *
     * @param target 目标 MAC
     * @return 102 字节载荷
     */
    public static byte[] magicPacket(LinkAddress target) {
        Objects.requireNonNull(target, "target");
        byte[] mac = target.toBytes();
        ByteBuffer buffer = ByteBuffer.allocate(6 + REPEAT * mac.length);
        for (int i = 0; i < 6; i++) {
            buffer.put((byte) 0xFF);
        }
        for (int i = 0; i < REPEAT; i++) {
            buffer.put(mac);
        }
        return buffer.array();
    }

    /**
     * 构造完整 WoL 帧（广播目的、本机 MAC 作为源）。
     *
     * @param source 源 MAC
     * @param target 目标 MAC
     * @return 完整以太网帧
     */
    public static LinkFrame frame(LinkAddress source, LinkAddress target) {
        return new LinkFrame(LinkAddress.BROADCAST, source, ETHERTYPE, magicPacket(target));
    }
}
