package com.chua.common.support.task.lazy.plugin;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.lazy.LazyRecord;
import com.chua.common.support.task.lazy.LazyStandardData;
import com.chua.common.support.task.lazy.LazyTaskContext;

import java.util.List;

/**
 * 门禁事件插件（SPI 名 {@code access-control}）：把门禁通行推送数据规范化为标准记录。
 *
 * <p>字段映射（标准模型对齐设备 webhook 的 {@code AccessRecordPush}，同时兼容常见别名）：</p>
 * <ul>
 *   <li>{@code id}：卡号 {@code cardNo/card_no/card/cardId/cardNumber}，缺失依次回落
 *       {@code userName/user_name/personName} → {@code doorId/door_id} →
 *       {@code deviceId/device_id} → {@code externalId/external_id}；</li>
 *   <li>{@code event}：显式 {@code eventType/event/event_type/action/type} 归一化；
 *       缺失时按方向生成 {@code access_in}/{@code access_out}，方向也缺失则为 {@code access}；</li>
 *   <li>{@code idempotencyKey}：显式幂等键/外部事件 ID，缺失取标准字段摘要；</li>
 *   <li>{@code timestamp}：{@code occurredAt/occurred_at/timestamp/swipeTime/...}，缺失取任务当前时间；</li>
 *   <li>{@code source}：{@code deviceId} 优先，其次 {@code doorId}。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Spi("access-control")
public class AccessControlEventPlugin extends AbstractDeviceEventPlugin {

    /**
     * 插件名
     */
    private static final String NAME = "access-control";

    /**
     * id 候选字段（按优先级）
     */
    private static final String[] ID_KEYS = {
            "cardNo", "card_no", "card", "cardId", "cardNumber", "card_number",
            "userName", "user_name", "personName",
            "doorId", "door_id", "deviceId", "device_id", "externalId", "external_id"
    };

    /**
     * 显式事件候选字段
     */
    private static final String[] EVENT_KEYS = {"eventType", "event_type", "event", "action", "type"};

    /**
     * 方向候选字段
     */
    private static final String[] DIRECTION_KEYS = {"direction", "dir", "inOut", "in_out"};

    /**
     * 时间候选字段
     */
    private static final String[] TIME_KEYS = {
            "occurredAt", "occurred_at", "timestamp", "swipeTime", "swipe_time",
            "eventTime", "event_time", "time"
    };

    /**
     * 来源候选字段
     */
    private static final String[] SOURCE_KEYS = {"deviceId", "device_id", "doorId", "door_id"};

    /**
     * 自动路由识别字段：出现任一门禁特征字段（卡号/门标识/人员/时间/事件类型）即认为属于本插件
     */
    private static final String[] SIGNATURE_KEYS = {
            "cardNo", "card_no", "card", "doorId", "door_id", "userName", "user_name",
            "occurredAt", "occurred_at", "swipeTime", "swipe_time", "eventType", "event_type"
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
            throw new IllegalArgumentException("门禁事件缺少 id（cardNo/doorId/deviceId/externalId 均为空）");
        }
        String event = normalizeEvent(firstText(data, EVENT_KEYS));
        if (event == null) {
            String direction = normalizeEvent(firstText(data, DIRECTION_KEYS));
            event = direction == null ? "access" : "access_" + direction;
        }
        String source = firstText(data, SOURCE_KEYS);
        Object rawTime = firstValue(data, TIME_KEYS);
        return List.of(buildRecord(data, context, id, event, source, rawTime));
    }
}
