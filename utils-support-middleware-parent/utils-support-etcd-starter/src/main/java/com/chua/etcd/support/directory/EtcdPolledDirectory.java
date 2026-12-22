package com.chua.etcd.support.directory;

import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.PolledDirectorySupport;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.spi.annotations.Spi;
import io.etcd.jetcd.ByteSequence;
import io.etcd.jetcd.Client;
import io.etcd.jetcd.KeyValue;
import io.etcd.jetcd.Watch;
import io.etcd.jetcd.options.GetOption;
import io.etcd.jetcd.options.WatchOption;
import io.etcd.jetcd.watch.WatchEvent;
import io.etcd.jetcd.watch.WatchResponse;
import io.etcd.jetcd.Response;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Watches an etcd v3 key prefix and translates revisioned KV changes to PolledDirectory events. */
@Spi("etcd")
public final class EtcdPolledDirectory implements PolledDirectory {

    private final String endpoint;
    private final String prefix;
    private final PolledDirectorySupport support = new PolledDirectorySupport("EtcdPolledDirectory");
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong position = new AtomicLong();
    private final AtomicLong lastEventRevision = new AtomicLong();
    private final Object lifecycleLock = new Object();
    private volatile DirectoryPollerEnvironment environment;
    private volatile Client client;
    private volatile Watch.Watcher watcher;

    /** Endpoint and prefix constructor used by ServiceProvider# getNewExtension. */
    public EtcdPolledDirectory(String endpoint, String prefix) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("etcd endpoint 不能为空");
        }
        if (prefix == null || prefix.isBlank()) {
            throw new IllegalArgumentException("etcd prefix 不能为空");
        }
        this.endpoint = endpoint.trim();
        this.prefix = prefix;
    }

    @Override
    public boolean isDelegatedOperatingSystem() {
        return true;
    }

    @Override
    public boolean isRunning() {
        return support.isRunning();
    }

    @Override
    public String currentPosition() {
        long revision = position.get();
        return revision <= 0 ? null : Long.toString(revision);
    }

    @Override
    public void seedPosition(String value) {
        if (isRunning()) {
            throw new IllegalStateException("etcd watch 已启动，不能修改续读 revision");
        }
        if (value == null || value.isBlank()) {
            position.set(0);
            return;
        }
        try {
            long revision = Long.parseLong(value.trim());
            if (revision <= 0) {
                throw new NumberFormatException("revision must be positive");
            }
            position.set(revision);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("etcd revision 必须是正整数", e);
        }
    }

    @Override
    public void addListener(PolledListener listener) {
        support.addListener(listener);
    }

    @Override
    public void start(DirectoryPollerEnvironment environment, DirectoryPollerExecutor ignored) {
        if (!support.markRunning()) {
            return;
        }
        if (closed.get()) {
            support.markStopped();
            throw new IllegalStateException("EtcdPolledDirectory 已关闭，需新建实例后启动");
        }
        this.environment = environment;
        Client opened = null;
        try {
            String username = property("username", null);
            String password = property("password", null);
            var builder = Client.builder().endpoints(endpoint).connectTimeout(java.time.Duration.ofSeconds(3));
            if (username != null && !username.isBlank()) {
                builder.user(ByteSequence.from(username, StandardCharsets.UTF_8));
            }
            if (password != null && !password.isBlank()) {
                builder.password(ByteSequence.from(password, StandardCharsets.UTF_8));
            }
            opened = builder.build();
            client = opened;
            ByteSequence keyPrefix = ByteSequence.from(prefix, StandardCharsets.UTF_8);
            long lastProcessedRevision = position.get();
            long startRevision;
            if (lastProcessedRevision > 0) {
                startRevision = Math.addExact(lastProcessedRevision, 1);
            } else {
                var snapshot = opened.getKVClient().get(keyPrefix,
                        GetOption.newBuilder().withPrefix(keyPrefix).build()).get(5, TimeUnit.SECONDS);
                lastProcessedRevision = snapshot.getHeader().getRevision();
                position.set(lastProcessedRevision);
                startRevision = Math.addExact(lastProcessedRevision, 1);
            }
            WatchOption option = WatchOption.newBuilder().withPrefix(keyPrefix)
                    .withRevision(startRevision).withPrevKV(true).build();
            Watch.Watcher createdWatcher = opened.getWatchClient().watch(keyPrefix, option, new Watch.Listener() {
                @Override
                public void onNext(WatchResponse response) {
                    for (WatchEvent event : response.getEvents()) {
                        fire(event);
                        lastEventRevision.accumulateAndGet(event.getKeyValue().getModRevision(), Math::max);
                    }
                    Response.Header header = response.getHeader();
                    long headerRevision = header == null ? 0 : header.getRevision();
                    position.accumulateAndGet(Math.max(headerRevision, lastEventRevision.get()), Math::max);
                }

                @Override
                public void onError(Throwable error) {
                    support.fireError("etcd://" + endpoint + prefix, null, error);
                }

                @Override
                public void onCompleted() {
                    // A compacted revision is delivered by etcd as a canceled/completed watch stream in jetcd 0.8.x.
                    // Surface completion as an overflow unless the caller explicitly closed the directory.
                    if (!closed.get() && support.isRunning()) {
                        support.fireError("etcd://" + endpoint + prefix, null,
                                new IllegalStateException("etcd watch completed without close; revision may be compacted"));
                    }
                }
            });
            synchronized (lifecycleLock) {
                if (closed.get() || !support.isRunning()) {
                    createdWatcher.close();
                } else {
                    watcher = createdWatcher;
                }
            }
        } catch (Exception e) {
            support.markStopped();
            if (opened != null) {
                opened.close();
            }
            client = null;
            throw new IllegalStateException("启动 etcd prefix watch 失败: " + endpoint + prefix, e);
        }
    }

    private void fire(WatchEvent event) {
        WatcherEvent type = event.getEventType() == WatchEvent.EventType.DELETE
                ? WatcherEvent.DELETE
                : (event.getKeyValue().getCreateRevision() == event.getKeyValue().getModRevision()
                ? WatcherEvent.CREATE : WatcherEvent.MODIFY);
        if (environment != null && !environment.hasEvent(type)) {
            return;
        }
        KeyValue value = event.getKeyValue();
        if (event.getEventType() == WatchEvent.EventType.DELETE && value == null) {
            support.fireError("etcd://" + endpoint + prefix, null,
                    new IllegalStateException("etcd DELETE event has no key value"));
            return;
        }
        String key = value.getKey().toString(StandardCharsets.UTF_8);
        support.fire(EventObserver.builder()
                .currentPath("etcd://" + endpoint + prefix)
                .triggerFile(key)
                .source(event.getEventType() == WatchEvent.EventType.DELETE
                        ? null : value.getValue().toString(StandardCharsets.UTF_8))
                .eventType(type)
                .build());
    }

    @Override
    public void upgrade() {
        // Watch is revision based and streams changes directly; no timer snapshot is needed.
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        support.markStopped();
        synchronized (lifecycleLock) {
            Watch.Watcher activeWatcher = watcher;
            watcher = null;
            if (activeWatcher != null) {
                activeWatcher.close();
            }
            Client activeClient = client;
            client = null;
            if (activeClient != null) {
                activeClient.close();
            }
        }
    }

    private String property(String name, String fallback) {
        return environment == null ? fallback : environment.getProperty(name, fallback);
    }
}
