# utils-support-etcd-starter

etcd v3 revision watch adapter for the common `PolledDirectory` SPI.

## SPI and configuration

Register `com.chua.common.support.lang.directory.PolledDirectory` with alias `etcd` and construct through `ServiceProvider`:

```java
PolledDirectory directory = ServiceProvider.of(PolledDirectory.class)
        .getNewExtension("etcd", "http://127.0.0.1:2379", "/apps/");
directory.addListener(listener);
directory.start(environment);
```

The constructor requires an etcd endpoint and an explicit prefix. Optional `DirectoryPollerEnvironment` properties are `username` and `password`. The adapter reads the prefix snapshot, starts watch at `snapshotRevision + 1`, then emits PUT as CREATE/MODIFY and DELETE as DELETE. `currentPosition()` returns the latest watch header revision, including progress revisions; `seedPosition()` accepts a positive integer revision for resume. A DELETE's event key comes from etcd's tombstone key-value response.

## Delivery limits

- This is a key/value change directory, not row-level database CDC; events contain key and value, with no table, primary key or before/after row image.
- etcd watch replays retained revisions, but a compacted start revision cannot be replayed. The adapter reports the watch error and does not silently reset to the latest revision.
- `PolledDirectory` has no asynchronous watch-ready handshake. The implementation establishes its snapshot before creating the watch, and etcd's revision cursor closes the write gap; callers should register listeners before `start()`. The initial snapshot is only a baseline: it does not synthesize CREATE events for existing keys.
- Real etcd server validation remains to be run; the current local verification covers compilation and SPI construction without connecting.

## Build and tests

```bash
mvn -o -f utils-support-middleware-parent/utils-support-etcd-starter/pom.xml compile -DskipTests
mvn -o -f utils-support-middleware-parent/utils-support-etcd-starter/pom.xml test '-Dmaven.test.skip=false' '-DskipTests=false'
```
