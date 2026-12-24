package com.chua.common.support.task.lazy.plugin;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.lazy.LazyRecord;
import com.chua.common.support.task.lazy.LazyStandardData;
import com.chua.common.support.task.lazy.LazyTaskContext;

import java.util.List;

/**
 * 车闸事件插件（SPI 名 {@code barrier-gate}）：把车闸/道闸推送数据规范化为标准记录。
 *
 * <p>字段映射（标准模型对齐设备 webhook 的 {@code VehiclePassPush}，同时兼容常见别名）：</p>
 * <ul>
 *   <li>{@code id}：车牌号 {@code plateNo/plate_no/plate/carNo/licensePlate/plateNumber}，
 *       缺失依次回落 {@code gateId/gate_id} → {@code deviceId/device_id} → {@code externalId/external_id}；</li>
 *   <li>{@code event}：显式 {@code event/eventType/event_type/action/type} 归一化；
 *       缺失时按方向生成 {@code pass_in}/{@code pass_out}，方向也缺失则为 {@code pass}；</li>
 *   <li>{@code idempotencyKey}：显式幂等键/外部事件 ID，缺失取标准字段摘要；</li>
 *   <li>{@code timestamp}：{@code passTime/pass_time/timestamp/eventTime/...}，缺失取任务当前时间；</li>
 *   <li>{@code source}：{@code deviceId} 优先，其次 {@code gateId}。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi("barrier-gate")
public class BarrierGateEventPlugin extends AbstractDeviceEventPlugin {

    /**
     * 插件名
     */
    private static final String NAME = "barrier-gate";

    /**
     * id 候选字段（按优先级）
     */
    private static final String[] ID_KEYS = {
            "plateNo", "plate_no", "plate", "carNo", "licensePlate", "plateNumber",
            "gateId", "gate_id", "deviceId", "device_id", "externalId", "external_id"
    };

    /**
     * 显式事件候选字段
     */
    private static final String[] EVENT_KEYS = {"event", "eventType", "event_type", "action", "type"};

    /**
     * 方向候选字段
     */
    private static final String[] DIRECTION_KEYS = {"direction", "dir", "inOut", "in_out"};

    /**
     * 时间候选字段
     */
    private static final String[] TIME_KEYS = {
            "timestamp", "passTime", "pass_time", "eventTime", "event_time",
            "occurredAt", "occurred_at", "time"
    };

    /**
     * 来源候选字段
     */
    private static final String[] SOURCE_KEYS = {"deviceId", "device_id", "gateId", "gate_id"};

    /**
     * 自动路由识别字段：出现任一车闸特征字段即认为属于本插件
     */
    private static final String[] SIGNATURE_KEYS = {
            "plateNo", "plate_no", "plate", "carNo", "licensePlate", "plateNumber",
            "gateId", "gate_id", "vehicleType", "vehicle_type", "passTime", "pass_time"
    };

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean supports(LazyStandardData data) {
        return hasAny(data, SIGNATURE_KEYS);
    }

    @Override
    public List<LazyRecord> normalize(LazyStandardData data, LazyTaskContext context) {
        String id = normalizeId(firstText(data, ID_KEYS));
        if (id == null) {
            throw new IllegalArgumentException("车闸事件缺少 id（plateNo/gateId/deviceId/externalId 均为空）");
        }
        String event = normalizeEvent(firstText(data, EVENT_KEYS));
        if (event == null) {
            String direction = normalizeEvent(firstText(data, DIRECTION_KEYS));
            event = direction == null ? "pass" : "pass_" + direction;
        }
        String source = firstText(data, SOURCE_KEYS);
        Object rawTime = firstValue(data, TIME_KEYS);
        return List.of(buildRecord(data, context, id, event, source, rawTime));
    }
}
