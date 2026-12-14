package com.chua.rfid.support.collector;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.collection.ActiveCollector;
import com.chua.datalake.support.spi.collection.ConfigurableCollector;
import com.chua.datalake.support.spi.collection.DataHandler;
import com.chua.modbus.support.ModbusClient;
import com.chua.modbus.support.ModbusProtocol;
import com.chua.modbus.support.ModbusSetting;
import com.chua.rfid.support.MethaneParser;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.model.MethaneReading;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 甲烷主动采集器：轮询读 Modbus 寄存器 + 长连接收私有上报帧，双通道同调度投递。
 *
 * <p>语义解析走 {@link MethaneParser} SPI（默认 {@code modbus} 内置实现），
 * 本类只负责通道调度、行拼装与投递：</p>
 * <ul>
 *   <li>{@code mode=poll}（默认）：经 {@link ModbusClient} 门面读保持寄存器
 *       （起始/个数取解析器口径），一次读覆盖湿度/温度/CH4 三项。</li>
 *   <li>{@code mode=push}：在本机 {@code listenPort} 起服务端 socket，
 *       设备长连接上报 {@code fe dc} 帧，按帧长切帧后交解析器。</li>
 *   <li>{@code mode=both}：两路并行，任一路失败只计数不打断另一路。</li>
 * </ul>
 *
 * <p>每条读数产出一行信封（{@code _methane_device/_methane_parser} 元信息 +
 * {@code ch4Ppm/tempC/humidityRh} 展开），单轮异常只计数不打断调度。</p>
 *
 * <pre>{@code
 * {"type":"methane","kind":"active","sources":["ch4-1"],"config":{
 *   "mode":"both","host":"192.168.1.20","port":502,"unitId":1,
 *   "listenPort":18090,"parser":"modbus","interval":1000}}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("methane")
public class MethaneActiveCollector implements ActiveCollector, ConfigurableCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "METHANE";

    /**
     * 默认轮询间隔（毫秒）。
     */
    public static final long DEFAULT_INTERVAL_MILLIS = 1_000L;

    /**
     * 默认解析器名。
     */
    public static final String DEFAULT_PARSER = "modbus";

    /**
     * 默认监听端口（上报模式，0 表示不监听）。
     */
    public static final int DEFAULT_LISTEN_PORT = 0;

    /**
     * 上报帧最大字节（防止对端持续灌数打爆内存）。
     */
    public static final int MAX_FRAME_BYTES = 64 * 1024;

    private volatile String mode = "poll";

    private volatile String parserName = DEFAULT_PARSER;

    /**
     * 脚本解析路径（{@code parserScript} 配置项；非空时走脚本解析，优先于 {@link #parserName}）。
     */
    private volatile String parserScript;

    /**
     * 脚本解析引擎（{@code parserEngine} 配置项）。
     */
    private volatile String parserEngine;

    /**
     * 脚本解析模式（{@code parserMode} 配置项，{@code script}/{@code bean}，{@code glue} 同 bean）。
     */
    private volatile String parserMode;

    private volatile String host = "127.0.0.1";

    private volatile int port = 502;

    private volatile int unitId = 1;

    private volatile int listenPort = DEFAULT_LISTEN_PORT;

    private volatile int connectTimeout = 5_000;

    private volatile int readTimeout = 3_000;

    private volatile int retries;

    private volatile long intervalMillis = DEFAULT_INTERVAL_MILLIS;

    private volatile String source = "methane";

    private volatile DataHandler handler;

    private volatile MethaneParser parser;

    private volatile ModbusClient client;

    private volatile ScheduledExecutorService scheduler;

    private volatile ExecutorService pushPool;

    private volatile ServerSocket serverSocket;

    private volatile boolean running;

    private final Map<String, String> topicToPipeline = new ConcurrentHashMap<>();

    private final Set<String> subscribedTopics = new CopyOnWriteArraySet<>();

    private final AtomicLong tickCount = new AtomicLong();

    private final AtomicLong receivedCount = new AtomicLong();

    private final AtomicLong eventCount = new AtomicLong();

    private final AtomicLong failureCount = new AtomicLong();

    private final AtomicLong skippedCount = new AtomicLong();

    private final AtomicLong pushFrameCount = new AtomicLong();

    private volatile String lastError;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public MethaneActiveCollector() {
    }

    /**
     * 按配置表设置参数（对应 {@code DlServiceDefinition.CollectorSpec#config}）。
     *
     * @param config 配置表，可为 null
     */
    @Override
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        String text = text(config, "mode");
        if (text != null) {
            mode = text.trim().toLowerCase(Locale.ROOT);
        }
        text = text(config, "parser");
        if (text != null) {
            parserName = text;
        }
        text = text(config, "parserScript");
        if (text != null) {
            parserScript = text;
        }
        text = text(config, "parserEngine");
        if (text != null) {
            parserEngine = text;
        }
        text = text(config, "parserMode");
        if (text != null) {
            parserMode = text;
        }
        text = text(config, "host");
        if (text != null) {
            host = text;
        }
        Integer num = integer(config, "port");
        if (num != null && num > 0) {
            port = num;
        }
        num = integer(config, "unitId");
        if (num == null) {
            num = integer(config, "slaveId");
        }
        if (num != null) {
            unitId = num;
        }
        num = integer(config, "listenPort");
        if (num != null && num >= 0) {
            listenPort = num;
        }
        num = integer(config, "connectTimeout");
        if (num != null && num > 0) {
            connectTimeout = num;
        }
        num = integer(config, "readTimeout");
        if (num != null && num > 0) {
            readTimeout = num;
        }
        num = integer(config, "retries");
        if (num != null && num >= 0) {
            retries = num;
        }
        Long millis = longValue(config, "interval");
        if (millis == null) {
            millis = longValue(config, "intervalMillis");
        }
        if (millis != null && millis > 0) {
            intervalMillis = millis;
        }
        text = text(config, "source");
        if (text != null) {
            source = text;
        }
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return port;
    }

    @Override
    public void start(int port) throws Exception {
        if (running) {
            return;
        }
        MethaneParser resolved = resolveParser();
        parser = resolved;
        boolean poll = pollEnabled();
        boolean push = pushEnabled();
        if (!poll && !push) {
            throw new IllegalStateException("甲烷采集模式非法: " + mode + "（应为 poll/push/both）");
        }
        if (push) {
            if (listenPort <= 0) {
                throw new IllegalStateException("甲烷上报模式缺少 listenPort 配置");
            }
            startPushServer();
        }
        if (poll) {
            if (!resolved.registerBased()) {
                throw new IllegalStateException("解析器 " + resolved.name() + " 不支持寄存器轮询通道");
            }
            ModbusClient created = createClient();
            created.connect();
            client = created;
            scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, "datalake-methane-collector");
                thread.setDaemon(true);
                return thread;
            });
            scheduler.scheduleWithFixedDelay(this::tickQuietly, 0L, intervalMillis, TimeUnit.MILLISECONDS);
        }
        running = true;
        log.info("[datalake-methane] 已启动: mode={}, parser={}, endpoint={}, listenPort={}, interval={}ms",
                mode, resolved.name(), describeEndpoint(), listenPort, intervalMillis);
    }

    @Override
    public void stop() {
        running = false;
        ScheduledExecutorService currentScheduler = scheduler;
        scheduler = null;
        if (currentScheduler != null) {
            currentScheduler.shutdownNow();
        }
        ExecutorService currentPool = pushPool;
        pushPool = null;
        if (currentPool != null) {
            currentPool.shutdownNow();
        }
        ServerSocket currentServer = serverSocket;
        serverSocket = null;
        if (currentServer != null) {
            try {
                currentServer.close();
            } catch (IOException ignored) {
                // 关闭失败只影响回收，不打断停止流程
            }
        }
        ModbusClient currentClient = client;
        client = null;
        if (currentClient != null) {
            try {
                currentClient.close();
            } catch (Throwable ignored) {
                // 关闭失败只影响回收，不打断停止流程
            }
        }
        log.info("[datalake-methane] 已停止: events={}, failures={}, pushFrames={}",
                eventCount.get(), failureCount.get(), pushFrameCount.get());
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void registerMapping(String topic, String pipelineId) {
        if (blank(topic) || blank(pipelineId)) {
            return;
        }
        topicToPipeline.put(topic, pipelineId);
        subscribedTopics.add(topic);
    }

    @Override
    public void unregisterMapping(String topic) {
        if (blank(topic)) {
            return;
        }
        topicToPipeline.remove(topic);
        subscribedTopics.remove(topic);
    }

    @Override
    public Map<String, String> getMappings() {
        return Map.copyOf(topicToPipeline);
    }

    @Override
    public Set<String> subscribedTopics() {
        return Set.copyOf(subscribedTopics);
    }

    @Override
    public void setHandler(DataHandler handler) {
        this.handler = handler;
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("protocol", PROTOCOL);
        status.put("running", running);
        status.put("mode", mode);
        status.put("parser", parser == null ? parserName : parser.name());
        status.put("endpoint", describeEndpoint());
        status.put("listenPort", listenPort);
        status.put("unitId", unitId);
        status.put("intervalMillis", intervalMillis);
        status.put("mappings", Map.copyOf(topicToPipeline));
        status.put("ticks", tickCount.get());
        status.put("eventCount", eventCount.get());
        status.put("received", receivedCount.get());
        status.put("delivered", eventCount.get());
        status.put("failureCount", failureCount.get());
        status.put("skippedCount", skippedCount.get());
        status.put("pushFrames", pushFrameCount.get());
        status.put("lastError", lastError);
        return status;
    }

    /**
     * 按配置解析甲烷解析器：配了 {@code parserScript} 时优先走脚本直走，
     * 否则按 {@code parser} 名取具名实现（取不到回落默认名）；取到的实例统一注入整表配置。
     *
     * @return 解析器实例
     */
    private MethaneParser resolveParser() {
        Map<String, Object> scriptConfig = new LinkedHashMap<>();
        scriptConfig.put("parserScript", parserScript);
        scriptConfig.put("parserEngine", parserEngine);
        scriptConfig.put("parserMode", parserMode);
        if (parserScript != null && !parserScript.isBlank()) {
            com.chua.rfid.support.parser.ScriptMethaneParser scriptParser =
                    new com.chua.rfid.support.parser.ScriptMethaneParser();
            scriptParser.configure(scriptConfig);
            return scriptParser;
        }
        MethaneParser found = lookup(parserName);
        if (found == null && !DEFAULT_PARSER.equals(parserName)) {
            found = lookup(DEFAULT_PARSER);
        }
        if (found == null) {
            throw new IllegalStateException("未找到甲烷解析器实现: " + parserName
                    + "（回落名 " + DEFAULT_PARSER + " 亦未注册）");
        }
        found.configure(scriptConfig);
        return found;
    }

    private static MethaneParser lookup(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            MethaneParser found = ServiceProvider.of(MethaneParser.class).getExtension(name);
            if (found != null) {
                return found;
            }
        } catch (RuntimeException ignored) {
            // 按名未命中走小写重试与回落
        }
        String lower = name.trim().toLowerCase(Locale.ROOT);
        if (!lower.equals(name)) {
            try {
                return ServiceProvider.of(MethaneParser.class).getExtension(lower);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private boolean pollEnabled() {
        return "poll".equals(mode) || "both".equals(mode);
    }

    private boolean pushEnabled() {
        return "push".equals(mode) || "both".equals(mode);
    }

    private ModbusClient createClient() {
        ModbusSetting setting = ModbusSetting.of(host, port)
                .setProtocol(ModbusProtocol.TCP)
                .setUnitId(unitId)
                .setConnectTimeout(connectTimeout)
                .setReadTimeout(readTimeout)
                .setRetries(retries);
        try {
            return ModbusClient.create(setting);
        } catch (RuntimeException e) {
            throw new IllegalStateException("Modbus 客户端创建失败: " + e.getMessage(), e);
        }
    }

    private String describeEndpoint() {
        return "modbus-tcp://" + host + ":" + port + "/unit-" + unitId;
    }

    /**
     * 单轮轮询：异常不外抛，避免打断调度。
     */
    private void tickQuietly() {
        if (!running) {
            return;
        }
        try {
            tick();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-methane] 轮询失败: {}", t.getMessage());
        }
    }

    /**
     * 一轮：读寄存器并解析投递一行。
     */
    private void tick() {
        tickCount.incrementAndGet();
        ModbusClient current = client;
        MethaneParser currentParser = parser;
        if (current == null || currentParser == null) {
            skippedCount.incrementAndGet();
            return;
        }
        int[] registers = current.readHoldingRegisters(
                currentParser.registerStart(), currentParser.registerCount());
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("source", source);
        context.put("timestamp", System.currentTimeMillis());
        MethaneReading reading = currentParser.parseRegisters(
                registers, String.valueOf(unitId), context);
        receivedCount.incrementAndGet();
        deliver(reading, "poll");
    }

    /**
     * 起上报服务端并逐连接读帧。
     */
    private void startPushServer() throws IOException {
        ServerSocket created = new ServerSocket(listenPort);
        serverSocket = created;
        pushPool = new ThreadPoolExecutor(0, Integer.MAX_VALUE, 60L, TimeUnit.SECONDS,
                new SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "datalake-methane-push");
            thread.setDaemon(true);
            return thread;
        });
        Thread acceptThread = new Thread(() -> acceptLoop(created), "datalake-methane-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private void acceptLoop(ServerSocket server) {
        while (running || !server.isClosed()) {
            try {
                Socket socket = server.accept();
                ExecutorService pool = pushPool;
                if (pool == null || pool.isShutdown()) {
                    socket.close();
                    continue;
                }
                pool.execute(() -> readFrames(socket));
            } catch (IOException e) {
                if (running) {
                    failureCount.incrementAndGet();
                    lastError = "accept: " + e.getMessage();
                    log.warn("[datalake-methane] 上报接入失败: {}", e.getMessage());
                }
                return;
            }
        }
    }

    /**
     * 单连接读帧循环：按上报帧长度切帧，畸形帧只计数不打断连接。
     *
     * @param socket 客户端连接
     */
    private void readFrames(Socket socket) {
        try (socket; InputStream in = socket.getInputStream()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while (running && (read = in.read(chunk)) >= 0) {
                buffer.write(chunk, 0, read);
                if (buffer.size() > MAX_FRAME_BYTES) {
                    throw new RfidException("甲烷上报帧超限: " + MAX_FRAME_BYTES + " 字节");
                }
                byte[] frame;
                while ((frame = nextFrame(buffer)) != null) {
                    handlePushFrame(frame);
                }
            }
        } catch (Throwable t) {
            if (running) {
                failureCount.incrementAndGet();
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log.warn("[datalake-methane] 上报连接断开: {}", t.getMessage());
            }
        }
    }

    /**
     * 从缓冲中切出一帧完整上报帧（不足一帧返回 null 并保留余字节）。
     *
     * @param buffer 待切缓冲
     * @return 一帧字节；无完整帧返回 null
     */
    static byte[] nextFrame(ByteArrayOutputStream buffer) {
        byte[] data = buffer.toByteArray();
        if (data.length < 17) {
            return null;
        }
        int dataLength = ((data[13] & 0xFF) << 8) | (data[14] & 0xFF);
        int total = 16 + dataLength + 1;
        if (data.length < total) {
            return null;
        }
        byte[] frame = java.util.Arrays.copyOf(data, total);
        buffer.reset();
        buffer.write(data, total, data.length - total);
        return frame;
    }

    private void handlePushFrame(byte[] frame) {
        pushFrameCount.incrementAndGet();
        MethaneParser currentParser = parser;
        if (currentParser == null) {
            skippedCount.incrementAndGet();
            return;
        }
        try {
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("source", source);
            context.put("timestamp", System.currentTimeMillis());
            List<MethaneReading> readings = currentParser.parseFrame(frame, context);
            if (readings == null || readings.isEmpty()) {
                return;
            }
            for (MethaneReading reading : readings) {
                receivedCount.incrementAndGet();
                deliver(reading, "push");
            }
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-methane] 上报帧解析失败: {}", t.getMessage());
        }
    }

    /**
     * 投递一条读数到管线（未绑定管线/无 handler 时只计数跳过）。
     *
     * @param reading 读数
     * @param channel 通道名（poll/push）
     */
    private void deliver(MethaneReading reading, String channel) {
        if (reading == null) {
            return;
        }
        String pipelineId = resolvePipeline();
        if (pipelineId == null || handler == null) {
            skippedCount.incrementAndGet();
            return;
        }
        try {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_methane_device", reading.deviceId());
            row.put("_methane_parser", parser == null ? parserName : parser.name());
            row.put("_methane_channel", channel);
            row.putAll(reading.toRow());
            DataEnvelope envelope = new DataEnvelope(row);
            envelope.setPipelineId(pipelineId);
            envelope.setTimestamp(reading.timestamp() > 0 ? reading.timestamp() : System.currentTimeMillis());
            envelope.setTopics(Set.of("methane"));
            envelope.setTraceId("methane-" + (eventCount.get() + 1));
            envelope.addTrace("[Methane] source=" + source + ", device=" + reading.deviceId());
            handler.handle(pipelineId, envelope);
            eventCount.incrementAndGet();
        } catch (Throwable t) {
            failureCount.incrementAndGet();
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log.warn("[datalake-methane] 行投递失败: {}", t.getMessage());
        }
    }

    /**
     * 解析源对应的管线：先精确匹配 source，再退化为唯一映射。
     *
     * @return 管线标识，未绑定返回 null
     */
    private String resolvePipeline() {
        String exact = topicToPipeline.get(source);
        if (exact != null) {
            return exact;
        }
        return topicToPipeline.size() == 1 ? topicToPipeline.values().iterator().next() : null;
    }

    private static String text(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Integer integer(Map<String, Object> config, String key) {
        Long value = longValue(config, key);
        return value == null ? null : value.intValue();
    }

    private static Long longValue(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
