package com.chua.common.support.concurrent.dispatcher.provider;

import com.chua.common.support.concurrent.dispatcher.DispatcherConfig;
import com.chua.common.support.concurrent.dispatcher.DispatcherDefinition;
import com.chua.common.support.concurrent.dispatcher.DispatcherProvider;
import com.chua.common.support.concurrent.threadflow.ThreadFlow;
import com.chua.common.support.concurrent.queue.LockFreeQueue;
import com.chua.common.support.concurrent.queue.LockFreeQueueFlow;
import com.chua.common.support.concurrent.queue.QueueType;
import com.chua.common.support.reflection.ReflectUtils;
import lombok.extern.slf4j.Slf4j;

import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;

/**
 * WAL（Write-Ahead log）分发器提供者。
 *
 * <p>双支杆架构：
 * <ul>
 *   <li><b>主支杆</b>：无锁队列（MpmcArrayQueue），数据直达消费者，零系统调用</li>
 *   <li><b>副支杆</b>：WAL + mmap 持久化，用于崩溃恢复</li>
 * </ul>
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
public class WalDispatcherProvider extends AbstractDispatcherProvider implements DispatcherProvider {

    /**
     * WAL 帧头魔数：WAL1
     */
    private static final int MAGIC = 0x57414C31;

    /**
     * 序列化器实例
     */
    private volatile com.chua.common.support.base.serialize.Serialization serializer;

    /**
     * 主题 -> WAL 日志文件映射
     */
    private final Map<String, WalLog> logs = new ConcurrentHashMap<>();

    /**
     * 主题 -> 订阅者列表映射
     */
    private final Map<String, List<DispatcherDefinition>> definitionMap = new ConcurrentHashMap<>();

    /**
     * 主题 -> 无锁快速队列映射（主支杆）
     */
    private final Map<String, LockFreeQueue<byte[]>> fastQueues = new ConcurrentHashMap<>();

    /**
     * 消费者线程池（虚拟线程，经 ThreadFlow 统一创建）
     */
    // 虚拟线程执行器，由 JVM 调度，不存在平台线程/任务队列堆积导致 OOM 的风险
    private final ExecutorService consumerExecutor = ThreadFlow.of("wal-consumer")
            .executorType(com.chua.common.support.concurrent.threadflow.ThreadExecutorType.VIRTUAL)
            .buildVirtualPool();

    /**
     * WAL 日志文件存储目录
     */
    private final Path logDir;

    /**
     * 关闭标志
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 快速队列类型（SPSC 单生产者单消费者，吞吐最高）
     */
    private static final QueueType FAST_QUEUE_TYPE = QueueType.SPSC;

    /**
     * 快速队列容量（2 的幂）
     */
    private static final int FAST_QUEUE_CAPACITY = 65536;

    /**
     * WAL 帧头大小（魔数 4 字节 + 长度 4 字节）
     */
    private static final int FRAME_HEADER_SIZE = 8;

    /**
     * mmap 每次扩容大小：64MB
     */
    private static final long MMAP_GROW = 64L * 1024 * 1024;

    /**
     * 创建 WalDispatcherProvider 实例
     * @param config config
     */
    public WalDispatcherProvider(DispatcherConfig config) {
        this(config, (String) null);
    }

    /**
     * 构造 WAL 分发器提供者，按 SPI 名称加载序列化器。
     *
     * @param config        分发器配置
     * @param serializerName 序列化器 SPI 名称（如 {@code fury}/{@code fory}/{@code jackson}），
     *                       为空时回退使用 config 中的序列化名称，再为空使用默认 Jackson
     */
    public WalDispatcherProvider(DispatcherConfig config, String serializerName) {
        this(config, resolveSerializer(
                StringUtils.isNotBlank(serializerName)
                        ? serializerName
                        : config.getSerializer()));
    }

    /**
     * 构造 WAL 分发器提供者，序列化器 SPI 名称统一从 {@link DispatcherConfig#getSerializer()} 读取。
     *
     * @param config 分发器配置（可含 serializer 序列化名称）
     */
    public WalDispatcherProvider(DispatcherConfig config,
                                 com.chua.common.support.base.serialize.Serialization serializer) {
        super(config);
        if (serializer == null) {
            serializer = new JacksonSerialization();
        }
        this.serializer = serializer;
        String dir = config.getDataPath() != null
                ? config.getDataPath()
                : System.getProperty("java.io.tmpdir") + "/wal-datasync";
        this.logDir = Paths.get(dir);
        try {
            Files.createDirectories(logDir);
        } catch (Exception e) {
            throw new RuntimeException("WAL 日志目录创建失败: " + logDir, e);
        }
    }

    /**
     * 按 SPI 名称解析序列化器。
     *
     * @param name 序列化器 SPI 名称（{@code fury}/{@code fory}/{@code jackson} 等），
     *             为空时使用 Jackson 默认实现
     * @return 解析出的序列化器，Spi 加载失败时回退 Jackson
     */
    private static com.chua.common.support.base.serialize.Serialization resolveSerializer(String name) {
        if (StringUtils.isBlank(name)) {
            return new JacksonSerialization();
        }
        try {
            com.chua.common.support.base.serialize.Serialization serialization =
                    ServiceProvider.of(com.chua.common.support.base.serialize.Serialization.class)
                            .getNewExtension(name);
            if (serialization != null) {
                log.info("WAL 序列化器已加载: {} -> {}", name, serialization.getClass().getName());
                return serialization;
            }
        } catch (Exception e) {
            log.warn("WAL 序列化器 SPI 加载失败: {}，回退 Jackson", name, e);
        }
        return new JacksonSerialization();
    }

    /**
     * 发布
     */
    @Override
    public void publish(String topic, Object body) {
        if (closed.get()) {
            return;
        }
        byte[] data = writeBody(body);
        if (data == null) {
            return;
        }
        // 副支杆：写入 WAL（持久化）
        getLog(topic).writeFrame(data);
        // 主支杆：写入无锁队列（快速消费）
        fastQueue(topic).offer(data);
    }

    /**
     * 获取或创建主题的无锁快速队列。
     * @param topic 方法入参 topic
     * @return LockFreeQueue 对象
     */
    private LockFreeQueue<byte[]> fastQueue(String topic) {
        return fastQueues.computeIfAbsent(topic, t -> LockFreeQueueFlow.create(FAST_QUEUE_TYPE, FAST_QUEUE_CAPACITY));
    }

    /**
     * 订阅
     */
    @Override
    public void subscribe(DispatcherDefinition definition) {
        for (var topic : definition.getTopics()) {
            var isFirst = definitionMap.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).isEmpty();
            definitionMap.get(topic).add(definition);
            if (isFirst && !closed.get()) {
                startConsumer(topic);
            }
        }
    }

    /**
     * 取消订阅
     */
    @Override
    public void unsubscribe(DispatcherDefinition definition) {
        for (var topic : definition.getTopics()) {
            var list = definitionMap.get(topic);
            if (list != null) {
                list.remove(definition);
                if (list.isEmpty()) {
                    definitionMap.remove(topic);
                }
            }
        }
    }

    /**
     * 关闭
     */
    @Override
    public void close() {
        closed.set(true);
        logs.values().forEach(WalLog::close);
        logs.clear();
        definitionMap.clear();
        fastQueues.clear();
    }

    /**
     * 获取或创建指定主题的 WAL 日志。
     * @param topic 方法入参 topic
     * @return WalLog 对象
     */
    private WalLog getLog(String topic) {
        return logs.computeIfAbsent(topic, t -> new WalLog(logDir.resolve("wal-" + t + ".log")));
    }

    /**
     * 启动消费者虚拟线程，从无锁快速队列读取并分发。
     * @param topic 方法入参 topic
     */
    private void startConsumer(String topic) {
        var queue = fastQueue(topic);
        consumerExecutor.submit(() -> {
            log.info("WAL 消费者已启动 topic={}", topic);
            try {
                while (!closed.get()) {
                    byte[] data = queue.poll();
                    if (data == null) {
                        Thread.onSpinWait();
                        continue;
                    }
                    dispatch(topic, data);
                }
            } catch (Exception ex) {
                if (!closed.get()) {
                    log.error("WAL 消费异常 topic={}", topic, ex);
                }
            }
            log.info("WAL 消费者已停止 topic={}", topic);
        });
    }

    /**
     * 分发已反序列化的消息到所有订阅者。
     * @param topic 方法入参 topic
     * @param data 数据，不允许为 null
     */
    private void dispatch(String topic, byte[] data) {
        var definitions = definitionMap.get(topic);
        if (definitions == null) {
            return;
        }
        Object payload = readBody(data);
        for (var def : definitions) {
            try {
                def.dispatch(payload);
            } catch (Exception e) {
                log.warn("订阅方法执行异常，topic={}", topic, e);
            }
        }
    }

    /**
     * 写入Body
     * @param body 请求体，不允许为 null
     * @return 结果值
     */
    private byte[] writeBody(Object body) {
        try {
            if (serializer == null) {
                return JacksonSerialization.INSTANCE.serialize(body);
            }
            synchronized (serializer) {
                return serializer.serialize(body);
            }
        } catch (Exception e) {
            log.warn("WAL 序列化失败", e);
            return null;
        }
    }

    /**
     * 读取Body
     * @param data 数据，不允许为 null
     * @return 对象 对象
     */
    private Object readBody(byte[] data) {
        try {
            if (serializer == null) {
                return JacksonSerialization.INSTANCE.deserialize(data, Object.class);
            }
            synchronized (serializer) {
                return serializer.deserialize(data, Object.class);
            }
        } catch (Exception e) {
            log.warn("WAL 反序列化失败，回退 Jackson", e);
            try {
                return JacksonSerialization.INSTANCE.deserialize(data, Object.class);
            } catch (Exception ex) {
                throw new RuntimeException("WAL 反序列化失败", ex);
            }
        }
    }

    /**
     * WAL 日志文件，封装 mmap 写入和提交位置追踪。
     *
     * @since 4.0.0.42
     */
    @Slf4j
    static class WalLog {

        /**
         * WAL 日志文件路径
         */
        final Path file;

        /**
         * 文件通道
         */
        private FileChannel channel;

        /**
         * mmap 读写缓冲区
         */
        private MappedByteBuffer mappedBuf;

        /**
         * 当前 mmap 映射大小
         */
        private long mappedSize = 0;

        /**
         * 是否启用 mmap
         */
        private volatile boolean useMmap = true;

        /**
         * 写入端已确认的提交位置，消费者仅读到该位置
         */
        final AtomicLong commitPos = new AtomicLong(0);

        /**
         * 写入锁，保证多线程并发 publish 时 mmap 写入原子性
         */
        private final Object writeLock = new Object();

        /**
         * Wal Log
         * @param file 路径
         * @return 返回值
        */
        WalLog(Path file) {
            this.file = file;
            try {
                if (!Files.exists(file)) {
                    Files.createFile(file);
                }
                channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.CREATE,
                        StandardOpenOption.READ);
                tryMmap();
            } catch (Exception e) {
                throw new RuntimeException("WAL 文件打开失败: " + file, e);
            }
        }

        /**
         * 尝试初始化 mmap 映射。
         */
        private void tryMmap() {
            try {
                long size = MMAP_GROW;
                mappedBuf = channel.map(FileChannel.MapMode.READ_WRITE, 0, size);
                mappedSize = size;
                log.info("WAL mmap 已启用 file={}", file.getFileName());
            } catch (Throwable t) {
                log.warn("WAL mmap 不可用，降级 I/O cause={}", t.getMessage(), t);
                useMmap = false;
                mappedBuf = null;
            }
        }

        /**
         * 确保 mmap 缓冲区有足够空间写入指定大小的数据。
         * @param needed 整数
         * @return 返回值
        */
        private void ensureMmap(int needed) {
            if (!useMmap || mappedBuf == null) {
                return;
            }
            int pos = mappedBuf.position();
            if (pos + needed <= mappedSize) {
                return;
            }
            try {
                long newSize = mappedSize + Math.max(MMAP_GROW, needed);
                mappedBuf = channel.map(FileChannel.MapMode.READ_WRITE, 0, newSize);
                mappedBuf.position(pos);
                mappedSize = newSize;
            } catch (Throwable t) {
                log.warn("WAL mmap 扩容失败，降级 I/O cause={}", t.getMessage(), t);
                useMmap = false;
                mappedBuf = null;
            }
        }

        /**
         * 写入一帧数据到 mmap。
         * <p>帧格式：魔数(4B) + 负载长度(4B) + 负载数据。</p>
         */
        void writeFrame(byte[] payload) {
            int frameSize = FRAME_HEADER_SIZE + payload.length;
            if (useMmap && mappedBuf != null) {
                synchronized (writeLock) {
                    if (useMmap && mappedBuf != null) {
                        ensureMmap(frameSize);
                        if (useMmap) {
                            int pos = mappedBuf.position();
                            int endPos = pos + frameSize;
                            mappedBuf.putInt(pos, MAGIC);
                            mappedBuf.putInt(pos + 4, payload.length);
                            mappedBuf.position(pos + FRAME_HEADER_SIZE);
                            mappedBuf.put(payload);
                            mappedBuf.position(endPos);
                            commitPos.set(endPos);
                            return;
                        }
                    }
                }
            }
            synchronized (writeLock) {
                try {
                    long pos = channel.position();
                    ByteBuffer hdr = ByteBuffer.allocate(FRAME_HEADER_SIZE);
                    hdr.putInt(MAGIC).putInt(payload.length).flip();
                    channel.write(hdr);
                    channel.write(ByteBuffer.wrap(payload));
                    commitPos.set(pos + FRAME_HEADER_SIZE + payload.length);
                } catch (Exception e) {
                    log.warn("WAL 写入失败 file={}", file, e);
                }
            }
        }

        /**
         * 关闭 WAL 日志，释放内存映射与文件通道。
         * <p>
         * Windows 下 {@code MappedByteBuffer} 只要还映射着，文件就删不掉（含 @TempDir 清理），
         * 只关 {@code FileChannel} 不够，必须先主动 {@code invokeCleaner} 解除映射——
         * 与 {@code SimpleWalLog.unmapMmap()} 同口径（{@code Unsafe.invokeCleaner} 无 ReflectUtils 替代）。
         * </p>
         */
        void close() {
            // 先解除 mmap，再关通道；顺序反了文件删不掉（Windows 文件锁定）
            // invokeCleaner 是静态方法，必须以 Unsafe 单例为 receiver 调用
            // （JDK 9+ 的 sun.misc.Unsafe.invokeCleaner 声明为 static，传 null receiver 会抛异常被吞掉，
            // 映射不解除，文件仍删不掉——与 SimpleWalLog.unmapMmap 的调用方式保持一致）。
            try {
                if (mappedBuf != null && UNMAP != null && UNMAP_INSTANCE != null) {
                    UNMAP.invoke(UNMAP_INSTANCE, mappedBuf);
                }
            } catch (Exception ignored) {
                // 解映射失败只记日志，通道仍走 try 关闭；文件删除由调用方重试兜底。
            }
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (Exception e) {
                log.debug("[wal] 关闭 WAL 文件通道失败，已忽略: {}", e.getMessage());
            }
        }

        /** {@code sun.misc.Unsafe.invokeCleaner(ByteBuffer)}，与 SimpleWalLog 同口径静态取法。 */
        private static final java.lang.reflect.Method UNMAP;
        /** {@code Unsafe.theUnsafe} 单例（invokeCleaner 的 receiver）。 */
        private static final Object UNMAP_INSTANCE;

        static {
            java.lang.reflect.Method method = null;
            Object instance = null;
            try {
                Class<?> unsafeCls = ReflectUtils.loadClass("sun.misc.Unsafe");
                java.lang.reflect.Field field = ReflectUtils.getDeclaredField(unsafeCls, "theUnsafe");
                ReflectUtils.setAccessibleAccessible(field);
                instance = field.get(null);
                method = ReflectUtils.getMethod(unsafeCls, "invokeCleaner", java.nio.ByteBuffer.class);
            } catch (Exception ignored) {
                method = null;
                instance = null;
            }
            UNMAP = method;
            UNMAP_INSTANCE = instance;
        }
    }
}