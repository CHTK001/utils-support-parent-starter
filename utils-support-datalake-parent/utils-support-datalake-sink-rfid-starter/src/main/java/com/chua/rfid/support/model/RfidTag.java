package com.chua.rfid.support.model;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 一次盘存命中的标签读数（不可变载体）。
 *
 * <p>字段口径与空口协议无关：{@code epc} 是标签主标识（UHF 为 EPC、HF/LF 为 UID），
 * {@code tid} 为芯片唯一标识（无则 null），功率/相位/天线由读写器按频段上报，
 * 设备不上报的项保持 {@code null} 而非伪造 0。用户区数据只在显式读取时出现
 * （见 {@code userData}），盘存轮本身不带用户区。</p>
 *
 * <p>下游落库/投递用 {@link #toRow()} 展开成行 Map，键名与数据湖管线约定一致：
 * {@code epc/tid/rssi_dbm/phase/antId/readCount/freqKhz/userDataHex}。</p>
 *
 * @param epc         标签主标识（十六进制大写文本，如 {@code E28011052000600E12345678}）
 * @param tid         芯片 TID（十六进制大写文本，可为 null）
 * @param rssiDbm     接收信号强度（dBm），设备不上报时为 null
 * @param phase       载波相位（弧度 0~2π），设备不上报时为 null
 * @param antennaId   天线编号（从 1 起），单天线设备为 1，未知为 null
 * @param readCount   本轮读到次数（同轮多读合并时累加）
 * @param frequencyKhz 读到时的载波频率（kHz），未知为 null
 * @param userData    用户区数据（仅显式读用户区时非空，原始字节的十六进制大写文本）
 * @param timestamp   读到时刻（毫秒）
 */
public record RfidTag(
        String epc,
        String tid,
        Integer rssiDbm,
        Double phase,
        Integer antennaId,
        int readCount,
        Integer frequencyKhz,
        String userData,
        long timestamp) {

    /**
     * 紧凑构造器：标识归一为大写十六进制文本，读次数下限 1。
     */
    public RfidTag {
        epc = normalizeHex(epc);
        tid = normalizeHex(tid);
        userData = normalizeHex(userData);
        if (readCount < 1) {
            readCount = 1;
        }
    }

    /**
     * 展开成行 Map（供数据湖管线与落库消费）。未上报字段不写键，避免用 0 冒充无数据。
     *
     * @return 行 Map
     */
    public Map<String, Object> toRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("epc", epc);
        if (tid != null) {
            row.put("tid", tid);
        }
        if (rssiDbm != null) {
            row.put("rssi_dbm", rssiDbm);
        }
        if (phase != null) {
            row.put("phase", phase);
        }
        if (antennaId != null) {
            row.put("antId", antennaId);
        }
        row.put("readCount", readCount);
        if (frequencyKhz != null) {
            row.put("freqKhz", frequencyKhz);
        }
        if (userData != null) {
            row.put("userDataHex", userData);
        }
        row.put("timestamp", timestamp);
        return row;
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
