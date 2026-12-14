package com.chua.rfid.support.model;

import com.chua.rfid.support.RfidBand;

import java.util.Locale;

/**
 * 标签读取请求（盘存后按需附带读取）。
 *
 * <p>参数超过 3 个时收敛为本对象（见全局规则十二）：目标标签、天线、要读的区一并携带，
 * 紧凑构造器做归一与防御（口令数组只读引用，调用方改动不影响本对象）。</p>
 *
 * @param band        频段（决定编解码走哪一家）
 * @param targetEpc   目标标签主标识（大写十六进制文本）；null 表示读盘存的第一张/任意一张
 * @param antennaId   天线编号（从 1 起）；null 表示全天线/设备默认
 * @param includeTid  盘存时是否附带 TID
 * @param userBank    要读的用户区库（0=保留区/RFU 口径同 EPC Gen2 MemBank；-1 表示不读用户区）
 * @param userAddress 字地址（16 位字为单位，与 EPC Gen2 口径一致；HF/LF 由编解码折算）
 * @param userWordCount 字数（每字 2 字节）
 * @param accessPassword 访问口令（十六进制或字节原文经 {@link #password(byte[])} 传入）；null 表示不带口令
 */
public record RfidReadRequest(
        RfidBand band,
        String targetEpc,
        Integer antennaId,
        boolean includeTid,
        int userBank,
        int userAddress,
        int userWordCount,
        byte[] accessPassword) {

    /**
     * 不读用户区的纯盘存请求（附带 TID 由参数决定）。
     */
    public static final int NO_USER_BANK = -1;

    /**
     * 紧凑构造器：频段缺省 UHF，目标标识归一，字地址/字数下限 0，口令防御拷贝。
     */
    public RfidReadRequest {
        if (band == null) {
            band = RfidBand.UHF_EPC_GEN2;
        }
        targetEpc = normalizeHex(targetEpc);
        if (userAddress < 0) {
            userAddress = 0;
        }
        if (userWordCount < 0) {
            userWordCount = 0;
        }
        if (userBank == NO_USER_BANK) {
            userWordCount = 0;
        }
        accessPassword = accessPassword == null ? null : accessPassword.clone();
    }

    /**
     * 口令防御拷贝（record 访问器默认返回内部数组引用，这里收口）。
     *
     * @return 口令副本，可为 null
     */
    @Override
    public byte[] accessPassword() {
        return accessPassword == null ? null : accessPassword.clone();
    }

    /**
     * 是否需要读用户区。
     *
     * @return 需要返回 {@code true}
     */
    public boolean readsUserData() {
        return userBank != NO_USER_BANK && userWordCount > 0;
    }

    /**
     * 构造仅盘存的请求（不读用户区）。
     *
     * @param band        频段
     * @param includeTid  是否附带 TID
     * @return 请求
     */
    public static RfidReadRequest inventoryOnly(RfidBand band, boolean includeTid) {
        return new RfidReadRequest(band, null, null, includeTid, NO_USER_BANK, 0, 0, null);
    }

    /**
     * 归一标识文本：去空白与分隔符后大写，空值归 null。
     *
     * @param value 原值
     * @return 大写十六进制文本或 null
     */
    static String normalizeHex(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = value.replace(" ", "").replace("-", "").replace(":", "").trim().toUpperCase(Locale.ROOT);
        return cleaned.isEmpty() ? null : cleaned;
    }
}
