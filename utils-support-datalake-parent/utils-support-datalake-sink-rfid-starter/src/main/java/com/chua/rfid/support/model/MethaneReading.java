package com.chua.rfid.support.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 甲烷传感器一次读数（不可变载体）。
 *
 * <p>字段口径与说明书一致：CH4 浓度（ppm）、温度（℃）、相对湿度（%RH）三项，
 * 设备不上报的项保持 {@code null} 而非伪造 0。下游投递用 {@link #toRow()} 展开成行 Map，
 * 键名与数据湖管线约定一致：{@code ch4Ppm/tempC/humidityRh/deviceId}。</p>
 *
 * @param deviceId  设备标识（Modbus 从站地址或上报帧设备 ID 十六进制文本）；未知为 null
 * @param ch4Ppm    甲烷浓度（ppm），寄存器原值 ×0.1；上报帧原值 ×0.1
 * @param tempC     温度（℃），寄存器原值 ×0.1；上报帧原值 ×0.1
 * @param humidityRh 相对湿度（%RH），寄存器原值 ×0.1；上报帧原值 ×0.1
 * @param timestamp 读到时刻（毫秒）
 */
public record MethaneReading(
        String deviceId,
        Double ch4Ppm,
        Double tempC,
        Double humidityRh,
        long timestamp) {

    /**
     * 展开成行 Map（供数据湖管线消费）。未上报字段不写键，避免用 0 冒充无数据。
     *
     * @return 行 Map
     */
    public Map<String, Object> toRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        if (deviceId != null) {
            row.put("deviceId", deviceId);
        }
        if (ch4Ppm != null) {
            row.put("ch4Ppm", ch4Ppm);
        }
        if (tempC != null) {
            row.put("tempC", tempC);
        }
        if (humidityRh != null) {
            row.put("humidityRh", humidityRh);
        }
        row.put("timestamp", timestamp);
        return row;
    }
}
