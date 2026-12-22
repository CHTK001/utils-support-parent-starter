package com.chua.common.support.network.link;

/**
 * 802.1Q / 802.1ad VLAN 标签（链路层通用对象）。
 *
 * @param tpid         标签协议标识（{@link #TPID_DOT1Q} / {@link #TPID_DOT1AD} / 0x9100）
 * @param vlanId       VLAN ID（0..4095）
 * @param priority     PCP 优先级（0..7）
 * @param dropEligible DEI / CFI 丢弃资格位
 * @author CH
 * @since 4.0.0.51
 */
public record LinkVlanTag(int tpid, int vlanId, int priority, boolean dropEligible) {

    /**
     * 802.1Q TPID
     */
    public static final int TPID_DOT1Q = 0x8100;

    /**
     * 802.1ad TPID
     */
    public static final int TPID_DOT1AD = 0x88A8;

    /**
     * 旧式 VLAN TPID
     */
    public static final int TPID_LEGACY = 0x9100;

    /**
     * 紧凑构造器校验。
     */
    public LinkVlanTag {
        if (tpid < 0 || tpid > 0xFFFF) {
            throw new IllegalArgumentException("VLAN TPID 超出 16 位范围: " + tpid);
        }
        if (vlanId < 0 || vlanId > 4095) {
            throw new IllegalArgumentException("VLAN ID 必须在 0..4095: " + vlanId);
        }
        if (priority < 0 || priority > 7) {
            throw new IllegalArgumentException("VLAN 优先级必须在 0..7: " + priority);
        }
    }

    /**
     * 创建默认 802.1Q、优先级 0 的 VLAN 标签。
     *
     * @param vlanId VLAN ID
     * @return 标签
     */
    public LinkVlanTag(int vlanId) {
        this(TPID_DOT1Q, vlanId, 0, false);
    }

    /**
     * 计算 16 位 TCI（PCP/DEI/VID）。
     *
     * @return TCI
     */
    public int tci() {
        return ((priority & 0x07) << 13)
                | ((dropEligible ? 1 : 0) << 12)
                | (vlanId & 0x0FFF);
    }

    /**
     * 从 TPID 与 TCI 构造标签。
     *
     * @param tpid 标签协议标识
     * @param tci  TCI 原始值
     * @return 标签
     */
    public static LinkVlanTag fromTci(int tpid, int tci) {
        int priority = (tci >>> 13) & 0x07;
        boolean dei = ((tci >>> 12) & 0x01) == 1;
        int vid = tci & 0x0FFF;
        return new LinkVlanTag(tpid, vid, priority, dei);
    }

    /**
     * 编码为 wire 格式 4 字节（TPID 高字节在前 + TCI 高字节在前）。
     *
     * @return 4 字节
     */
    public byte[] toBytes() {
        int tci = tci();
        return new byte[]{
                (byte) ((tpid >>> 8) & 0xFF),
                (byte) (tpid & 0xFF),
                (byte) ((tci >>> 8) & 0xFF),
                (byte) (tci & 0xFF)};
    }
}
