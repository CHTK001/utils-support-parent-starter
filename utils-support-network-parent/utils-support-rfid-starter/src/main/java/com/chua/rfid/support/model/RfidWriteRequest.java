package com.chua.rfid.support.model;

import com.chua.rfid.support.RfidBand;

import java.util.Locale;

/**
 * 标签写入请求（写用户区）。
 *
 * <p>参数超过 3 个时收敛为本对象：目标标签、天线、区地址与数据一并携带。
 * 数据按原始字节保存，门面只负责下发；十六进制文本入参由
 * {@link #ofHex(RfidBand, String, int, int, String)} 折算。</p>
 *
 * @param band      频段（决定编解码走哪一家）
 * @param targetEpc 目标标签主标识（大写十六进制文本）；null 表示写盘存的第一张/任意一张
 * @param antennaId 天线编号（从 1 起）；null 表示全天线/设备默认
 * @param userBank  目标库（0=保留区/RFU 口径同 EPC Gen2 MemBank）
 * @param userAddress 字地址（16 位字为单位）
 * @param data      要写的数据（原始字节，防御拷贝）
 * @param accessPassword 访问口令；null 表示不带口令
 */
public record RfidWriteRequest(
        RfidBand band,
        String targetEpc,
        Integer antennaId,
        int userBank,
        int userAddress,
        byte[] data,
        byte[] accessPassword) {

    /**
     * 紧凑构造器：频段缺省 UHF，目标标识归一，地址下限 0，数据与口令防御拷贝。
     */
    public RfidWriteRequest {
        if (band == null) {
            band = RfidBand.UHF_EPC_GEN2;
        }
        targetEpc = normalizeHex(targetEpc);
        if (userAddress < 0) {
            userAddress = 0;
        }
        data = data == null ? new byte[0] : data.clone();
        accessPassword = accessPassword == null ? null : accessPassword.clone();
    }

    /**
     * 数据防御拷贝。
     *
     * @return 数据副本
     */
    @Override
    public byte[] data() {
        return data.clone();
    }

    /**
     * 口令防御拷贝。
     *
     * @return 口令副本，可为 null
     */
    @Override
    public byte[] accessPassword() {
        return accessPassword == null ? null : accessPassword.clone();
    }

    /**
     * 按十六进制文本数据构造（空白与分隔符容忍）。
     *
     * @param band        频段
     * @param targetEpc   目标标签主标识
     * @param userBank    目标库
     * @param userAddress 字地址
     * @param dataHex     数据的十六进制文本
     * @return 请求
     */
    public static RfidWriteRequest ofHex(RfidBand band, String targetEpc, int userBank,
                                         int userAddress, String dataHex) {
        return new RfidWriteRequest(band, targetEpc, null, userBank, userAddress,
                decodeHex(dataHex), null);
    }

    /**
     * 十六进制文本转字节（非法文本抛可读异常，不静默吞）。
     *
     * @param hex 十六进制文本，可为 null（按空数据）
     * @return 字节数组
     */
    static byte[] decodeHex(String hex) {
        if (hex == null) {
            return new byte[0];
        }
        String cleaned = hex.replace(" ", "").replace("-", "").replace(":", "").trim();
        if (cleaned.isEmpty()) {
            return new byte[0];
        }
        if ((cleaned.length() & 1) != 0) {
            throw new IllegalArgumentException("RFID 数据Hex长度必须为偶数: " + cleaned.length());
        }
        byte[] result = new byte[cleaned.length() / 2];
        for (int i = 0; i < result.length; i++) {
            int high = Character.digit(cleaned.charAt(i * 2), 16);
            int low = Character.digit(cleaned.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException("RFID 数据不是合法Hex: " + cleaned);
            }
            result[i] = (byte) ((high << 4) | low);
        }
        return result;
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
