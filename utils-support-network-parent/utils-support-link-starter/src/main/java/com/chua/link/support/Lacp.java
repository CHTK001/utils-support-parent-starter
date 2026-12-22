package com.chua.link.support;

import com.chua.common.support.network.link.LinkAddress;
import com.chua.common.support.network.link.LinkEtherType;
import com.chua.common.support.network.link.LinkFrame;

import java.util.Arrays;

/**
 * LACP（Link Aggregation Control Protocol，802.3ad）被动解析门户。
 *
 * <p>LACPDU 目的 MAC {@code 01:80:C2:00:00:02}，EtherType {@code 0x8809}，
 * 载荷首字节为 subtype {@code 0x01}（LACP），之后是版本、actor/partner 信息。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class Lacp {

    /**
     * LACP 目的组播 MAC
     */
    public static final LinkAddress DESTINATION = LinkAddress.parse("01:80:C2:00:00:02");
    /**
     * LACP EtherType（Slow Protocols）
     */
    public static final int ETHERTYPE = 0x8809;
    /**
     * LACP subtype
     */
    public static final int SUBTYPE_LACP = 0x01;

    Lacp() {
    }

    /**
     * 判断帧是否是 LACPDU。
     *
     * @param frame 帧
     * @return 是 LACP 返回 true
     */
    public static boolean isLacp(LinkFrame frame) {
        if (frame == null || frame.etherType() != ETHERTYPE || !frame.destination().equals(DESTINATION)) {
            return false;
        }
        byte[] payload = frame.payload();
        return payload.length >= 2 && (payload[0] & 0xFF) == SUBTYPE_LACP;
    }

    /**
     * 解析 LACPDU 的 actor/partner 系统 MAC 与端口。
     *
     * @param frame LACP 帧
     * @return 解析结果；非 LACP 帧返回 null
     */
    public static Info parse(LinkFrame frame) {
        if (!isLacp(frame)) {
            return null;
        }
        byte[] payload = frame.payload();
        // Actor 信息：version@1, actor_key@6-7, actor_port@8-9, actor_sys_pri@10-11, actor_mac@12-17
        // Partner 信息：partner_key@22-23, partner_port@24-25, partner_sys_pri@26-27, partner_mac@28-33
        LinkAddress actorMac = payload.length >= 18
                ? LinkAddress.of(Arrays.copyOfRange(payload, 12, 18)) : LinkAddress.ZERO;
        LinkAddress partnerMac = payload.length >= 34
                ? LinkAddress.of(Arrays.copyOfRange(payload, 28, 34)) : LinkAddress.ZERO;
        int actorPort = payload.length >= 10 ? LinkProtocolBytes.u16(payload, 8) : 0;
        int partnerPort = payload.length >= 26 ? LinkProtocolBytes.u16(payload, 24) : 0;
        return new Info(actorMac, actorPort, partnerMac, partnerPort);
    }

    /**
     * LACP 参与方信息。
     *
     * @param actorMac   本端系统 MAC
     * @param actorPort  本端端口
     * @param partnerMac 对端系统 MAC
     * @param partnerPort 对端端口
     */
    public record Info(LinkAddress actorMac, int actorPort, LinkAddress partnerMac, int partnerPort) {
    }
}
