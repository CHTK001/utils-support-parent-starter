package com.chua.mqtt.support.collector;

/**
 * MQTT 5 被动采集器连接配置。
 *
 * @param brokerUrl Broker 地址（如 {@code tcp://localhost:1883}）
 * @param clientId  客户端标识
 * @param topic     订阅主题，支持 {@code +}/{@code #}
 * @param qos       订阅 QoS（0/1/2）
 * @param username  用户名，可为 null
 * @param password  密码，可为 null
 * @author CH
 * @since 4.0.0.51
 */
public record MqttCollectorConfig(String brokerUrl,
                                  String clientId,
                                  String topic,
                                  int qos,
                                  String username,
                                  String password) {

    /**
     * 紧凑构造器：补默认值。
     */
    public MqttCollectorConfig {
        brokerUrl = brokerUrl == null || brokerUrl.isBlank() ? "tcp://localhost:1883" : brokerUrl;
        clientId = clientId == null || clientId.isBlank()
                ? "datalake-mqtt-" + System.currentTimeMillis() : clientId;
        qos = qos < 0 || qos > 2 ? 1 : qos;
    }
}
