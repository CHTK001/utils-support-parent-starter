package com.chua.pulsar.support.stream;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.stream.change.StreamChangeEvent;
import com.chua.common.support.stream.change.StreamChangeListener;
import com.chua.common.support.stream.change.StreamChangeSource;
import lombok.extern.slf4j.Slf4j;
import org.apache.pulsar.client.api.ClientBuilder;
import org.apache.pulsar.client.api.Message;
import org.apache.pulsar.client.api.MessageId;
import org.apache.pulsar.client.api.PulsarClient;
import org.apache.pulsar.client.api.PulsarClientException;
import org.apache.pulsar.client.api.Reader;
import org.apache.pulsar.client.api.ReaderBuilder;

import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pulsar 持久化事件流适配（SPI 别名 {@code pulsar-stream}）。
 *
 * <p>位点即 Pulsar {@link MessageId} 的 Base64 字符串，{@code currentPosition()} 是最后成功处理的
 * 消息 ID，{@code seedPosition(id)} 用 {@code startMessageId(id)} 从该消息之后续读（Pulsar Reader
 * 默认 startMessageId 为排他起点；不加 startMessageIdInclusive，否则会重投 seed 本身）。与 Kafka 适配一样使用 Reader（非消费组确认），至少一次语义由调用方
 * 保存位点实现：回调抛异常不推进位点，下一次从旧位点重读。</p>
 *
 * <p>Reader 的位点由调用方管理，不向 broker 提交消费组位点；无 seed 时从 {@link MessageId#earliest}
 * 读取当前保留的最早消息。Pulsar 历史受 topic 的 retention / TTL 策略约束，被裁剪的消息无法恢复。</p>
 */
@Slf4j
@Spi("pulsar-stream")
public class PulsarStreamChangeSource implements StreamChangeSource {

    private final String serviceUrl;
    private final String topic;
    private final Properties clientProps;
    private final int receiveTimeoutSeconds;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicReference<String> position = new AtomicReference<>();
    private final AtomicReference<String> seed = new AtomicReference<>();
    private volatile Thread worker;
    private volatile StreamChangeListener listener;
    private volatile Reader<byte[]> activeReader;

    public PulsarStreamChangeSource(String serviceUrl, String topic) {
        this(serviceUrl, topic, new Properties(), 1);
    }

    public PulsarStreamChangeSource(String serviceUrl, String topic, Properties clientProps,
                                    int receiveTimeoutSeconds) {
        this.serviceUrl = require(serviceUrl, "serviceUrl");
        this.topic = require(topic, "topic");
        this.clientProps = clientProps == null ? new Properties() : (Properties) clientProps.clone();
        this.receiveTimeoutSeconds = Math.max(1, Math.min(60, receiveTimeoutSeconds));
    }

    @Override
    public String type() {
        return "pulsar-stream";
    }

    @Override
    public synchronized void start(StreamChangeListener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("事件监听器不能为空");
        }
        if (running.get()) {
            return;
        }
        this.listener = listener;
        running.set(true);
        worker = Thread.ofVirtual().name("pulsar-stream-" + topic).start(this::runLoop);
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public String currentPosition() {
        return position.get();
    }

    @Override
    public void seedPosition(String value) {
        if (running.get()) {
            throw new IllegalStateException("消费已启动，不能修改 Pulsar 位点");
        }
        if (value != null && !value.isBlank()) {
            // Validate the MessageId encoding before accepting it.
            decode(value);
            seed.set(value);
        } else {
            seed.set(null);
        }
    }

    @Override
    public synchronized void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        Thread thread = worker;
        worker = null;
        if (thread != null) {
            thread.interrupt();
        }
        Reader<byte[]> reader = activeReader;
        activeReader = null;
        if (reader != null) {
            try {
                reader.close();
            } catch (Exception error) {
                log.warn("[pulsar-stream] 关闭 Reader 失败: {}", error.getMessage(), error);
            }
        }
        listener = null;
    }

    private void runLoop() {
        PulsarClient client = null;
        Reader<byte[]> reader = null;
        try {
            ClientBuilder builder = PulsarClient.builder().serviceUrl(serviceUrl);
            if (!clientProps.isEmpty()) {
                builder.loadConf(stringMap(clientProps));
            }
            client = builder.build();
            ReaderBuilder<byte[]> readerBuilder = client.newReader(org.apache.pulsar.client.api.Schema.BYTES)
                    .topic(topic)
                    .startMessageId(initialMessageId());
            Reader<byte[]> created = readerBuilder.create();
            if (!running.get()) {
                return;
            }
            activeReader = created;
            if (!running.get()) {
                activeReader = null;
                return;
            }
            pollLoop(() -> receive(created));
        } catch (Throwable error) {
            if (running.get()) {
                log.warn("[pulsar-stream] 消费循环异常: {}", error.getMessage(), error);
                notifyError(error);
            }
        } finally {
            activeReader = null;
            closeQuietly(reader);
            closeQuietly(client);
            running.set(false);
        }
    }

    /** Test seam: runs the delivery loop without a broker. */
    void startForTest(java.util.function.Supplier<Message<byte[]>> pollSource, StreamChangeListener listener) {
        this.listener = listener;
        running.set(true);
        try {
            pollLoop(pollSource);
        } finally {
            close();
        }
    }

    private void pollLoop(java.util.function.Supplier<Message<byte[]>> pollSource) {
        while (running.get()) {
            Message<byte[]> message = pollSource.get();
            if (message == null) {
                continue;
            }
            try {
                if (!deliver(message)) {
                    continue;
                }
                position.set(encode(message.getMessageId()));
            } finally {
                message.release();
            }
        }
    }

    private Message<byte[]> receive(Reader<byte[]> reader) {
        try {
            return reader.readNext(receiveTimeoutSeconds, TimeUnit.SECONDS);
        } catch (PulsarClientException.TimeoutException timeout) {
            return null;
        } catch (PulsarClientException error) {
            throw new IllegalStateException("Pulsar 读取消息失败", error);
        }
    }

    private boolean deliver(Message<byte[]> message) {
        StreamChangeListener targetListener = listener;
        if (targetListener == null) {
            return false;
        }
        String id = encode(message.getMessageId());
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            byte[] data = message.getData();
            fields.put("value", data == null ? "" : new String(data, java.nio.charset.StandardCharsets.UTF_8));
            if (message.hasKey()) {
                fields.put("key", message.getKey());
            }
            fields.putAll(message.getProperties());
            targetListener.onChange(new StreamChangeEvent(topic, id, fields,
                    Instant.ofEpochMilli(message.getPublishTime())));
            return true;
        } catch (Exception error) {
            notifyError(error);
            return false;
        }
    }

    private void notifyError(Throwable error) {
        StreamChangeListener targetListener = listener;
        if (targetListener != null) {
            try {
                targetListener.onError(error);
            } catch (RuntimeException ignored) {
                // error callback cannot terminate the consumer loop
            }
        }
    }

    private MessageId initialMessageId() {
        String initial = seed.get();
        return initial == null ? MessageId.earliest : decode(initial);
    }

    static MessageId decode(String base64) {
        try {
            return MessageId.fromByteArray(Base64.getDecoder().decode(base64));
        } catch (Exception error) {
            throw new IllegalArgumentException("Pulsar 位点必须是 MessageId 的 Base64 字符串", error);
        }
    }

    static String encode(MessageId messageId) {
        return Base64.getEncoder().encodeToString(messageId.toByteArray());
    }

    private static Map<String, Object> stringMap(Properties props) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String name : props.stringPropertyNames()) {
            result.put(name, props.getProperty(name));
        }
        return result;
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // already stopping
            }
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
    }
}
