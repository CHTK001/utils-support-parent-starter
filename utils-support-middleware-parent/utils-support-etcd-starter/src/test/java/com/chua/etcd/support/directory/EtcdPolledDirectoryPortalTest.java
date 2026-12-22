package com.chua.etcd.support.directory;

import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.spi.ServiceProvider;
import io.etcd.jetcd.ByteSequence;
import io.etcd.jetcd.Client;
import io.etcd.jetcd.options.DeleteOption;
import io.etcd.jetcd.options.GetOption;
import io.etcd.jetcd.options.PutOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** etcd watch SPI construction and revision contract tests. */
class EtcdPolledDirectoryPortalTest {

    @Test
    void spiConstructsEtcdDirectoryWithoutOpeningAConnection() {
        PolledDirectory directory = ServiceProvider.of(PolledDirectory.class)
                .getNewExtension("etcd", "http://127.0.0.1:2379", "/apps/");
        assertNotNull(directory, "etcd PolledDirectory alias must be indexed");
        assertFalse(directory.isRunning());
        assertEquals(null, directory.currentPosition());
        assertDoesNotThrow(directory::close);
    }

    @Test
    void endpointAndPrefixAreRequiredAndRevisionMustBePositiveInteger() {
        assertThrows(IllegalArgumentException.class, () -> new EtcdPolledDirectory(" ", "/apps/"));
        assertThrows(IllegalArgumentException.class, () -> new EtcdPolledDirectory("http://127.0.0.1:2379", " "));
        EtcdPolledDirectory directory = new EtcdPolledDirectory("http://127.0.0.1:2379", "/apps/");
        assertThrows(IllegalArgumentException.class, () -> directory.seedPosition("0"));
        assertThrows(IllegalArgumentException.class, () -> directory.seedPosition("abc"));
        directory.seedPosition("42");
        assertEquals("42", directory.currentPosition());
        directory.close();
    }

    @Test
    void realEtcdWatchMapsPutDeleteAndResumesFromRevision() throws Exception {
        String endpoint = System.getProperty("etcd.probe.endpoint");
        Assumptions.assumeTrue(endpoint != null && !endpoint.isBlank(),
                "set -Detcd.probe.endpoint to run real etcd watch validation");
        String prefix = "/accept/" + UUID.randomUUID() + "/";
        ByteSequence prefixBytes = ByteSequence.from(prefix, StandardCharsets.UTF_8);
        ByteSequence key = ByteSequence.from(prefix + "value", StandardCharsets.UTF_8);
        List<EventObserver> events = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        try (Client client = Client.builder().endpoints(endpoint).build()) {
            long snapshotRevision = client.getKVClient().get(prefixBytes,
                    GetOption.newBuilder().withPrefix(prefixBytes).build()).get(5, TimeUnit.SECONDS)
                    .getHeader().getRevision();
            PolledDirectory directory = ServiceProvider.of(PolledDirectory.class)
                    .getNewExtension("etcd", endpoint, prefix);
            directory.addListener(new PolledListener() {
                @Override public void onCreate(WatcherEvent type, EventObserver observer) { events.add(observer); }
                @Override public void onModify(WatcherEvent type, EventObserver observer) { events.add(observer); }
                @Override public void onDelete(WatcherEvent type, EventObserver observer) { events.add(observer); }
                @Override public void onError(WatcherEvent type, EventObserver observer, Throwable failure) {
                    error.compareAndSet(null, failure);
                }
            });
            directory.start(new DirectoryPollerEnvironment(Set.of(
                    WatcherEvent.CREATE, WatcherEvent.MODIFY, WatcherEvent.DELETE), 0, TimeUnit.MILLISECONDS));
            try {
                client.getKVClient().put(key, ByteSequence.from("one", StandardCharsets.UTF_8))
                        .get(5, TimeUnit.SECONDS);
                awaitEvents(events, 1, error);
                client.getKVClient().put(key, ByteSequence.from("two", StandardCharsets.UTF_8))
                        .get(5, TimeUnit.SECONDS);
                awaitEvents(events, 2, error);
                client.getKVClient().delete(key, DeleteOption.DEFAULT).get(5, TimeUnit.SECONDS);
                awaitEvents(events, 3, error);
                assertEquals(List.of(WatcherEvent.CREATE, WatcherEvent.MODIFY, WatcherEvent.DELETE),
                        events.stream().map(EventObserver::getEventType).toList());
                assertEquals(key.toString(StandardCharsets.UTF_8), events.get(2).getTriggerFile());
                assertTrue(Long.parseLong(directory.currentPosition()) > snapshotRevision);
                String resumeAt = directory.currentPosition();
                directory.close();

                PolledDirectory resumed = ServiceProvider.of(PolledDirectory.class)
                        .getNewExtension("etcd", endpoint, prefix);
                resumed.seedPosition(resumeAt);
                List<EventObserver> resumedEvents = new CopyOnWriteArrayList<>();
                resumed.addListener(new PolledListener() {
                    @Override public void onCreate(WatcherEvent type, EventObserver observer) { resumedEvents.add(observer); }
                    @Override public void onModify(WatcherEvent type, EventObserver observer) { resumedEvents.add(observer); }
                });
                resumed.start(new DirectoryPollerEnvironment(Set.of(
                        WatcherEvent.CREATE, WatcherEvent.MODIFY, WatcherEvent.DELETE), 0, TimeUnit.MILLISECONDS));
                try {
                    client.getKVClient().put(key, ByteSequence.from("after-resume", StandardCharsets.UTF_8))
                            .get(5, TimeUnit.SECONDS);
                    awaitEvents(resumedEvents, 1, error);
                    assertEquals(WatcherEvent.CREATE, resumedEvents.get(0).getEventType());
                } finally {
                    resumed.close();
                }
            } finally {
                directory.close();
                client.getKVClient().delete(prefixBytes, DeleteOption.newBuilder().withPrefix(prefixBytes).build())
                        .get(5, TimeUnit.SECONDS);
            }
        }
    }

    private static void awaitEvents(List<EventObserver> events, int count, AtomicReference<Throwable> error)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (events.size() < count && error.get() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(null, error.get(), "etcd watch must not report an error");
        assertTrue(events.size() >= count, "timed out waiting for etcd watch events; got=" + events.size());
    }
}
