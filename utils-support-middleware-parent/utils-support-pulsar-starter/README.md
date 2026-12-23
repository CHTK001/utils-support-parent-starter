# utils-support-pulsar-starter

Pulsar 持久化事件流适配：实现 common 层 `StreamChangeSource` 契约，以 Pulsar `MessageId` 为游标把 topic 暴露为可回放事件流（SPI 别名 `pulsar-stream`）。

- **模块坐标**：`com.chua:utils-support-pulsar-starter:4.0.0.51`（版本随父模块 `utils-support-middleware-parent`）
- **JDK**：Java 25
- **基础包名**：`com.chua.pulsar.support.stream`

## 快速开始

```java
StreamChangeSource source = ServiceProvider.of(StreamChangeSource.class)
        .getNewExtension("pulsar-stream", "pulsar://127.0.0.1:6650", "persistent://public/default/events");
source.seedPosition(savedBase64MessageId); // 可选，null 表示从 MessageId.earliest 起读
source.start(event -> {
    // event.id() = MessageId 的 Base64 字符串，可作为下次 seedPosition 的位点
    process(event.fields().get("value"));
    savePosition(event.id());
});
// ...
source.close();
```

## 位点与语义

- 位点格式：`MessageId.toByteArray()` 的 Base64 字符串；`currentPosition()` 是最后成功投递的消息 ID。
- `seedPosition(id)` 用 `startMessageId(id)` 从该消息之后续读（Pulsar Reader 的排他起点；不加 `startMessageIdInclusive`，否则重投 seed 本身）。
- 回调抛异常不推进位点、不提交消费组位点（Reader 模式）；调用方需自己持久化 `currentPosition()`，实现至少一次消费。
- 未指定 seed 时从 `MessageId.earliest` 读取当前保留的最早消息；Pulsar 历史受 topic 的 retention / TTL 约束，被裁剪的消息不可恢复。
- 单 topic 顺序消费；未实现 multi-topic 合并游标、消费组确认或事务。

## 依赖

```text
utils-support-pulsar-starter
├── org.apache.pulsar:pulsar-client        # 版本由 middleware 父 POM 单源管理（4.2.6）
└── com.chua:utils-support-common-starter  # StreamChangeSource SPI 契约与基础工具
```

## 测试

```text
mvn -o -pl utils-support-middleware-parent/utils-support-pulsar-starter test \
    -Dtest=PulsarStreamChangePortalTest -DskipTests=false -Dmaven.test.skip=false
```

真实 broker 用例由 `-Dstream.probe.pulsar.url=pulsar://<host>:6650` 门控；未配置时自动跳过。
