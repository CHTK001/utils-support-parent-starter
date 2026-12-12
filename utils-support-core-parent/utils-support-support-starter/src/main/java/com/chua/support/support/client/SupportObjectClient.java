package com.chua.support.support.client;

import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.network.tcp.TcpClient;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.support.support.protocol.SupportAuth;
import com.chua.support.support.protocol.SupportFragment;
import com.chua.support.support.protocol.SupportFrame;
import com.chua.support.support.protocol.SupportManifest;
import com.chua.support.support.spi.SupportUpdateListener;
import lombok.extern.slf4j.Slf4j;

import java.io.Closeable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 客户端拉取器：定时向服务端拉清单，有新版才拉分片、拼源码、喂 Marker 建对象、原子换入。
 *
 * <p>对象由客户端自己登记（{@link #register}）：objectId、Marker 名、构造参数在本地
 * 配置里一次性定死，服务端只管按 objectId 发对应源码——客户端不向服务端声明
 * “我要用哪个 Marker”，避免服务端替客户端决定执行形态。</p>
 *
 * <p>失败语义：任一步失败（网络、验签、哈希、分片缺片、编译失败）只记日志并回调
 * {@link SupportUpdateListener#onFailed}，持有器里的旧对象保持服务，下一轮拉取重试。</p>
 */
@Slf4j
public final class SupportObjectClient implements Closeable {

    /** 本地登记项：一个 objectId 的 Marker 选择与构造参数。 */
    public record Registration(String objectId, String markerName, Object[] constructorArgs) {

        /**
         * 紧凑构造器：归一并防御拷贝构造参数。
         *
         * @throws IllegalArgumentException 字段非法时
         */
        public Registration {
            if (objectId == null || objectId.isBlank()) {
                throw new IllegalArgumentException("objectId 不能为空");
            }
            objectId = objectId.trim();
            if (markerName == null || markerName.isBlank()) {
                markerName = "dynamic";
            }
            markerName = markerName.trim();
            constructorArgs = constructorArgs == null ? new Object[0] : Arrays.copyOf(constructorArgs, constructorArgs.length);
        }
    }

    private static final long DEFAULT_MANIFEST_MAX_AGE_MILLIS = 5 * 60 * 1000L;
    private static final int DEFAULT_MAX_SOURCE_BYTES = 8 * 1024 * 1024;

    private final TcpClient transport;
    private final String host;
    private final int port;
    private final String appKey;
    private final String secret;
    private final String manifestVerifySecret;
    private final long manifestMaxAgeMillis;
    private final int maxSourceBytes;
    private final java.util.Map<String, Registration> registrations = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, SupportObjectHolder> holders = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.List<SupportUpdateListener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final SecureRandom random = new SecureRandom();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean polling = new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile ScheduledExecutorService scheduler;

    /**
     * 构造（不自动启动，登记完调用 {@link #start}）。
     *
     * @param transport            传输客户端（通常 JdkTcpClient，已按 keylog 配好 encrypt）
     * @param host                 服务端主机
     * @param port                 服务端端口
     * @param appKey               客户端标识（appkey 模式）
     * @param secret               与服务端共享的身份密钥
     * @param manifestVerifySecret 清单验签密钥，空表示不验签（与服务端签发口径一致）
     */
    public SupportObjectClient(TcpClient transport, String host, int port, String appKey, String secret, String manifestVerifySecret) {
        this(transport, host, port, appKey, secret, manifestVerifySecret,
                DEFAULT_MANIFEST_MAX_AGE_MILLIS, DEFAULT_MAX_SOURCE_BYTES);
    }

    /**
     * 构造（带清单年龄与源码上限）。
     *
     * @param transport            传输客户端
     * @param host                 服务端主机
     * @param port                 服务端端口
     * @param appKey               客户端标识
     * @param secret               身份共享密钥，空按未配置处理并拒绝拉取
     * @param manifestVerifySecret 清单验签密钥，空表示不验签
     * @param manifestMaxAgeMillis 清单允许最大年龄，小于等于 0 表示不校验
     * @param maxSourceBytes       单对象源码字节上限，必须大于 0
     */
    public SupportObjectClient(TcpClient transport, String host, int port, String appKey, String secret,
                               String manifestVerifySecret, long manifestMaxAgeMillis, int maxSourceBytes) {
        this.transport = Objects.requireNonNull(transport, "transport");
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("host 不能为空");
        }
        this.host = host.trim();
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("port 非法: " + port);
        }
        this.port = port;
        this.appKey = appKey == null ? "" : appKey.trim();
        this.secret = secret;
        this.manifestVerifySecret = manifestVerifySecret == null ? "" : manifestVerifySecret;
        this.manifestMaxAgeMillis = manifestMaxAgeMillis;
        if (maxSourceBytes <= 0) {
            throw new IllegalArgumentException("maxSourceBytes 必须大于 0: " + maxSourceBytes);
        }
        this.maxSourceBytes = maxSourceBytes;
    }

    /**
     * 本地登记一个对象（一般只在初始化时调用一次）。
     *
     * @param registration 登记项
     * @return 本对象（链式）
     */
    public SupportObjectClient register(Registration registration) {
        Objects.requireNonNull(registration, "registration");
        registrations.put(registration.objectId(), registration);
        holders.computeIfAbsent(registration.objectId(), SupportObjectHolder::new);
        return this;
    }

    /**
     * 添加更新监听。
     *
     * @param listener 监听器
     * @return 本对象（链式）
     */
    public SupportObjectClient addListener(SupportUpdateListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
        return this;
    }

    /**
     * 已登记的对象标识（宿主装配层做持有器注册表时用）。
     *
     * @return 不可变集合视图（登记后实时变化）
     */
    public java.util.Set<String> registeredObjectIds() {
        return java.util.Set.copyOf(registrations.keySet());
    }

    /**
     * 取对象持有器（未登记返回 null）。
     *
     * @param objectId 对象标识
     * @return 持有器或 null
     */
    public SupportObjectHolder holder(String objectId) {
        return holders.get(objectId);
    }

    /**
     * 取当前对象实例（未登记或未建返回 null）。
     *
     * @param objectId 对象标识
     * @return 实例或 null
     */
    public Object get(String objectId) {
        SupportObjectHolder holder = holders.get(objectId);
        return holder == null ? null : holder.get();
    }

    /**
     * 取当前对象实例并转期望类型。
     *
     * @param objectId 对象标识
     * @param type     期望类型
     * @param <T>      类型参数
     * @return 实例或 null（类型不符亦返回 null）
     */
    public <T> T getAs(String objectId, Class<T> type) {
        SupportObjectHolder holder = holders.get(objectId);
        return holder == null ? null : holder.getAs(type);
    }

    /**
     * 启动定时拉取（单飞：上一轮没完不叠下一轮，失败按退避间隔重试）。
     *
     * @param intervalMillis 拉取间隔（毫秒）
     * @param initialDelayMillis 首次延迟（毫秒）
     */
    public void start(long intervalMillis, long initialDelayMillis) {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "support-object-poll");
            thread.setDaemon(true);
            return thread;
        });
        long delay = Math.max(0, initialDelayMillis);
        scheduler.scheduleWithFixedDelay(this::pollAllQuietly, delay, Math.max(100, intervalMillis), TimeUnit.MILLISECONDS);
        log.info("[support] 拉取已启动: {}:{} interval={}ms 登记={}", host, port, intervalMillis, registrations.keySet());
    }

    /**
     * 立即拉一轮（同步执行，供初始化与测试用；失败不抛，回调失败监听）。
     */
    public void pollOnce() {
        if (!polling.compareAndSet(false, true)) {
            return;
        }
        try {
            for (Registration registration : registrations.values()) {
                try {
                    pollOne(registration);
                } catch (Exception e) {
                    notifyFailed(registration.objectId(), holderVersion(registration.objectId()), e);
                }
            }
        } finally {
            polling.set(false);
        }
    }

    /**
     * 当前版本号（未登记为 0）。
     *
     * @param objectId 对象标识
     * @return 版本号
     */
    public long currentVersion(String objectId) {
        return holderVersion(objectId);
    }

    private long holderVersion(String objectId) {
        SupportObjectHolder holder = holders.get(objectId);
        return holder == null ? 0 : holder.version();
    }

    private void pollAllQuietly() {
        if (!running.get()) {
            return;
        }
        try {
            pollOnce();
        } catch (Throwable e) {
            log.warn("[support] 本轮拉取异常: {}", e.getMessage(), e);
        }
    }

    private void pollOne(Registration registration) throws Exception {
        if (appKey.isBlank() || secret == null || secret.isBlank()) {
            throw new IllegalStateException("客户端 appKey/secret 未配置，拒绝拉取");
        }
        String objectId = registration.objectId();
        SupportObjectHolder holder = holders.get(objectId);
        long known = holder.version();

        // 1) 拉清单：版本未变则短路，不拉分片、不重编译
        SupportFrame.PullRequest manifestReq = new SupportFrame.PullRequest(
                SupportFrame.OP_MANIFEST, objectId, known, -1, signedAuth(manifestDigest(objectId, known, -1, SupportFrame.OP_MANIFEST)));
        byte[] manifestFrame = transport.call(host, port, manifestReq.encode());
        SupportFrame.PullResponse manifestResp = SupportFrame.PullResponse.decodeManifest(manifestFrame, objectId);
        if (manifestResp.status() == SupportFrame.STATUS_NOT_CHANGED) {
            notifyNotChanged(objectId, known);
            return;
        }
        if (manifestResp.status() != SupportFrame.STATUS_OK || manifestResp.manifest() == null) {
            throw new IllegalStateException("拉清单失败: status=" + manifestResp.status() + " msg=" + manifestResp.message());
        }
        SupportManifest manifest = manifestResp.manifest();

        if (manifest.expired(System.currentTimeMillis(), manifestMaxAgeMillis)) {
            throw new IllegalStateException("清单已过期: objectId=" + objectId + " version=" + manifest.version()
                    + " issuedAt=" + manifest.issuedAt());
        }
        if (manifest.sourceLength() > maxSourceBytes) {
            throw new IllegalStateException("源码超过本地上限: objectId=" + objectId
                    + " declared=" + manifest.sourceLength() + " max=" + maxSourceBytes);
        }

        // 2) 验清单签名（配了验签密钥时 fail-closed：无签名或签不对直接拒）
        if (!manifestVerifySecret.isBlank()) {
            String expected = SupportAuth.hmacHex(manifestVerifySecret, manifest.signContent());
            if (manifest.signature().isBlank()
                    || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                    manifest.signature().getBytes(StandardCharsets.UTF_8))) {
                throw new IllegalStateException("清单验签失败: objectId=" + objectId + " version=" + manifest.version());
            }
        }
        if (manifest.version() <= known) {
            // 服务端清单不比本地新（回放或竞态）：不拉分片
            notifyNotChanged(objectId, known);
            return;
        }

        // 3) 逐片拉齐并重组源码（任一片校验不过即整轮失败，不拼半成品）
        byte[] source = pullAndAssemble(manifest);

        // 4) 喂 Marker 建新对象（建失败保持旧对象）
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension(registration.markerName());
        if (marker == null) {
            throw new IllegalStateException("Marker 未注册: " + registration.markerName());
        }
        Object[] args = Arrays.copyOf(registration.constructorArgs(), registration.constructorArgs().length);
        Object instance = marker.createObject(new String(source, StandardCharsets.UTF_8), args);
        if (instance == null) {
            throw new IllegalStateException("Marker 建对象失败（返回 null）: objectId=" + objectId
                    + " marker=" + registration.markerName() + " version=" + manifest.version());
        }

        // 5) 原子换入；换入成功才关旧实例并通知监听，换入失败关掉刚建的新实例
        SupportObjectHolder.Snapshot next = new SupportObjectHolder.Snapshot(
                manifest.version(), instance, marker.getScriptClassLoader());
        SupportObjectHolder.Snapshot previous = holder.replaceFrom(known, next);
        if (previous == null) {
            closeSnapshot(next);
            notifyNotChanged(objectId, known);
            return;
        }
        closeSnapshot(previous);
        notifyUpdated(objectId, manifest.version(), instance);
    }

    private byte[] pullAndAssemble(SupportManifest manifest) throws Exception {
        byte[] assembled = new byte[manifest.sourceLength()];
        for (int i = 0; i < manifest.fragmentCount(); i++) {
            SupportFrame.PullRequest req = new SupportFrame.PullRequest(
                    SupportFrame.OP_FRAGMENT, manifest.objectId(), manifest.version(), i,
                    signedAuth(manifestDigest(manifest.objectId(), manifest.version(), i, SupportFrame.OP_FRAGMENT)));
            byte[] frame = transport.call(host, port, req.encode());
            SupportFrame.PullResponse resp = SupportFrame.PullResponse.decodeFragment(frame, manifest.objectId(), manifest.version());
            if (resp.status() != SupportFrame.STATUS_OK || resp.fragment() == null) {
                throw new IllegalStateException("拉分片失败: objectId=" + manifest.objectId()
                        + " index=" + i + " status=" + resp.status() + " msg=" + resp.message());
            }
            SupportFragment fragment = resp.fragment();
            if (!fragment.belongsTo(manifest) || !fragment.verify()) {
                throw new IllegalStateException("分片校验失败: objectId=" + manifest.objectId()
                        + " index=" + i + " version=" + fragment.version());
            }
            int[] range = manifest.fragmentRange(i);
            byte[] data = fragment.bytes();
            if (data.length != range[1] - range[0]) {
                throw new IllegalStateException("分片长度与清单不符: objectId=" + manifest.objectId()
                        + " index=" + i + " 期望=" + (range[1] - range[0]) + " 实际=" + data.length);
            }
            System.arraycopy(data, 0, assembled, range[0], data.length);
        }
        if (!manifest.matchesSource(assembled)) {
            throw new IllegalStateException("整源校验失败: objectId=" + manifest.objectId()
                    + " version=" + manifest.version() + " 期望SHA=" + manifest.sourceSha256());
        }
        return assembled;
    }

    private String manifestDigest(String objectId, long knownVersion, int index, byte op) {
        return SupportFrame.digest(new SupportFrame.PullRequest(op, objectId, knownVersion, index, null));
    }

    private SupportAuth signedAuth(String payloadDigest) {
        String nonce = newNonce();
        long now = System.currentTimeMillis();
        return SupportAuth.signed(appKey, secret, now, nonce, payloadDigest);
    }

    private String newNonce() {
        byte[] buf = new byte[16];
        random.nextBytes(buf);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : buf) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private void notifyUpdated(String objectId, long version, Object instance) {
        for (SupportUpdateListener listener : listeners) {
            try {
                listener.onUpdated(objectId, version, instance);
            } catch (Exception e) {
                log.warn("[support] 更新监听回调异常: objectId={} err={}", objectId, e.getMessage(), e);
            }
        }
    }

    private void notifyFailed(String objectId, long version, Throwable throwable) {
        log.warn("[support] 拉取/更新失败: objectId={} version={} err={}", objectId, version, throwable.getMessage(), throwable);
        for (SupportUpdateListener listener : listeners) {
            try {
                listener.onFailed(objectId, version, throwable);
            } catch (Exception e) {
                log.warn("[support] 失败监听回调异常: objectId={} err={}", objectId, e.getMessage(), e);
            }
        }
    }

    private void notifyNotChanged(String objectId, long version) {
        for (SupportUpdateListener listener : listeners) {
            try {
                listener.onNotChanged(objectId, version);
            } catch (Exception e) {
                log.warn("[support] 未变监听回调异常: objectId={} err={}", objectId, e.getMessage(), e);
            }
        }
    }

    private static void closeInstance(Object instance) {
        if (instance instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("[support] 关闭旧实例失败: {}", e.getMessage(), e);
            }
        }
    }

    private static void closeSnapshot(SupportObjectHolder.Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        closeInstance(snapshot.instance());
        ClassLoader classLoader = snapshot.classLoader();
        if (classLoader instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("[support] 关闭旧类加载器失败: {}", e.getMessage(), e);
            }
        }
    }

    /**
     * 关闭拉取线程并摘除全部持有器（不关闭外部传入的 transport，其生命周期归调用方）。
     */
    @Override
    public void close() {
        running.set(false);
        ScheduledExecutorService currentScheduler = scheduler;
        scheduler = null;
        if (currentScheduler != null) {
            currentScheduler.shutdownNow();
        }
        holders.values().forEach(holder -> {
            SupportObjectHolder.Snapshot snapshot = holder.snapshot();
            holder.clear();
            closeSnapshot(snapshot);
        });
    }
}
