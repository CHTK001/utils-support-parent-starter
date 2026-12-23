package com.chua.nats.support.stream;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.stream.change.StreamChangeEvent;
import com.chua.common.support.stream.change.StreamChangeListener;
import com.chua.common.support.stream.change.StreamChangeSource;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.Options;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.AckPolicy;
import io.nats.client.api.ConsumerConfiguration;
import io.nats.client.api.DeliverPolicy;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * NATS JetStream persistent event stream adapter.
 *
 * <p>This adapter deliberately uses the native pull consumer API instead of
 * {@code NatsClient.StreamOperation.subscribe}: the latter owns a fixed durable
 * consumer name and acknowledges every callback automatically. This source owns
 * its pull subscription, acknowledges only after a successful listener callback,
 * and exposes the JetStream stream sequence as a decimal cursor.</p>
 *
 * <p>The cursor is {@code <stream-sequence>}. A seed is a last successfully
 * processed sequence, so a new ephemeral pull consumer starts at {@code seed+1}.
 * The stream's retention policy remains the history boundary; this adapter does
 * not create a durable server-side checkpoint.</p>
 */
@Slf4j
@Spi("nats-stream")
public class NatsStreamChangeSource implements StreamChangeSource {

    private final String serviceUrl;
    private final String stream;
    private final String subject;
    private final Properties connectionProperties;
    private final int batchSize;
    private final long fetchTimeoutMillis;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicReference<String> position = new AtomicReference<>();
    private final AtomicReference<String> seed = new AtomicReference<>();
    private volatile Thread worker;
    private volatile StreamChangeListener listener;
    private volatile Connection activeConnection;
    private volatile JetStreamSubscription activeSubscription;

    public NatsStreamChangeSource(String serviceUrl, String stream, String subject) {
        this(serviceUrl, stream, subject, new Properties(), 10, 1000);
    }

    public NatsStreamChangeSource(String serviceUrl, String stream, String subject,
                                  Properties connectionProperties, int batchSize,
                                  long fetchTimeoutMillis) {
        this.serviceUrl = require(serviceUrl, "serviceUrl");
        this.stream = require(stream, "stream");
        this.subject = require(subject, "subject");
        this.connectionProperties = connectionProperties == null
                ? new Properties() : (Properties) connectionProperties.clone();
        this.batchSize = Math.max(1, Math.min(256, batchSize));
        this.fetchTimeoutMillis = Math.max(100, Math.min(30_000, fetchTimeoutMillis));
    }

    @Override
    public String type() {
        return "nats-stream";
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
        worker = Thread.ofVirtual().name("nats-stream-" + stream).start(this::runLoop);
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
            throw new IllegalStateException("消费已启动，不能修改 NATS JetStream 位点");
        }
        if (value != null && !value.isBlank()) {
            parsePosition(value);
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
        JetStreamSubscription subscription = activeSubscription;
        activeSubscription = null;
        if (subscription != null) {
            try {
                subscription.unsubscribe();
            } catch (Exception error) {
                log.debug("[nats-stream] 取消 pull subscription 失败: {}", error.getMessage());
            }
        }
        Connection connection = activeConnection;
        activeConnection = null;
        if (connection != null) {
            try {
                connection.close();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        listener = null;
    }

    private void runLoop() {
        Connection connection = null;
        JetStreamSubscription subscription = null;
        try {
            Options.Builder options = Options.builder().server(serviceUrl);
            applyConnectionProperties(options);
            connection = Nats.connect(options.build());
            JetStream jetStream = connection.jetStream();
            subscription = jetStream.subscribe(subject, pullOptions());
            if (!running.get()) {
                return;
            }
            activeConnection = connection;
            activeSubscription = subscription;
            pollLoop(subscription);
        } catch (Throwable error) {
            if (running.get()) {
                log.warn("[nats-stream] 消费循环异常: {}", error.getMessage(), error);
                notifyError(error);
            }
        } finally {
            activeSubscription = null;
            activeConnection = null;
            if (subscription != null) {
                try {
                    subscription.unsubscribe();
                } catch (Exception ignored) {
                    // already stopping
                }
            }
            closeQuietly(connection);
            running.set(false);
        }
    }

    private void pollLoop(JetStreamSubscription subscription) {
        while (running.get()) {
            for (Message message : subscription.fetch(batchSize, Duration.ofMillis(fetchTimeoutMillis))) {
                if (!running.get()) {
                    return;
                }
                if (deliver(message)) {
                    message.ack();
                } else if (running.get()) {
                    message.nak();
                }
            }
        }
    }

    private boolean deliver(Message message) {
        StreamChangeListener targetListener = listener;
        if (targetListener == null || !message.isJetStream() || message.metaData() == null) {
            return false;
        }
        String id = Long.toString(message.metaData().streamSequence());
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("value", new String(message.getData(), StandardCharsets.UTF_8));
            if (message.getSubject() != null) {
                fields.put("subject", message.getSubject());
            }
            targetListener.onChange(new StreamChangeEvent(stream, id, fields, Instant.now()));
            position.set(id);
            return true;
        } catch (Exception error) {
            notifyError(error);
            return false;
        }
    }

    private PullSubscribeOptions pullOptions() {
        long startSequence = seed.get() == null ? 0 : parsePosition(seed.get()) + 1;
        ConsumerConfiguration.Builder config = ConsumerConfiguration.builder()
                .ackPolicy(AckPolicy.Explicit)
                .deliverPolicy(startSequence == 0 ? DeliverPolicy.All : DeliverPolicy.ByStartSequence);
        if (startSequence > 0) {
            config.startSequence(startSequence);
        }
        return PullSubscribeOptions.builder()
                .stream(stream)
                .configuration(config.build())
                .build();
    }

    private void applyConnectionProperties(Options.Builder options) {
        String username = connectionProperties.getProperty("user");
        String password = connectionProperties.getProperty("password");
        if (username != null && password != null) {
            options.userInfo(username, password);
        }
        String token = connectionProperties.getProperty("token");
        if (token != null && !token.isBlank()) {
            options.token(token);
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

    static long parsePosition(String value) {
        try {
            long result = Long.parseLong(value);
            if (result < 0) {
                throw new NumberFormatException("negative");
            }
            return result;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("NATS JetStream 位点必须是非负 stream sequence", error);
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " 不能为空");
        }
        return value;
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
}
