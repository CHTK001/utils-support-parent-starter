package com.chua.common.support.lang.directory;

import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.provider.FileSystemPolledDirectory;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PolledDirectory} 门户测试：本地文件系统目录监听的真实事件链路。
 *
 * <p>门户口径：调用方只经 SPI 取实现、`addListener` + `start(env)` 起监听、
 * 靠 {@link PolledListener} 收事件、`close()` 停；因此断言落在
 * 「创建/修改/删除是否真的回调、路径是否正确、停止后是否真的停」上，
 * 不测内部 WatchService 线程实现。</p>
 *
 * <p>本机可自证的是 {@code filesystem} 实现（委托 JDK WatchService）；
 * 其余实现（ftp / sftp / debezium / sqlite / tshark …）需要对应外部资源，
 * 这里只断言注册表契约。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class PolledDirectoryTest {

    /**
     * 注册表与取用约定：实现需要构造参数（目录/连接信息），因此
     * 名称目录（getExtensions）可列举，无参 getExtension 不为必须，
     * 真正的门户入口是带参 {@code getNewExtension(name, path)}。
     *
     * @param dir 临时目录
     */
    @Test
    void registryExposesLocalFilesystemImplementation(@TempDir Path dir) {
        ServiceProvider<PolledDirectory> provider = ServiceProvider.of(PolledDirectory.class);
        Set<String> names = provider.getExtensions();
        assertFalse(names.isEmpty(), "至少必须登记本地文件系统实现");
        assertTrue(names.contains("FILESYSTEM"), "filesystem 必须登记为 SPI 名称，实际 " + names);

        // 这些实现都依赖构造参数（监听目录/主机/凭据），无参实例化必然不可用
        assertNull(provider.getExtension("filesystem"),
                "需要构造参数的实现不能通过无参 getExtension 取得");
        assertNull(provider.getExtension("no-such-directory-provider"));

        PolledDirectory constructed = provider.getNewExtension("filesystem", dir.toString());
        assertNotNull(constructed, "带参取用必须能拿到实现");
        assertTrue(constructed instanceof FileSystemPolledDirectory);
        assertTrue(constructed.isDelegatedOperatingSystem(), "文件系统实现应委托 OS 事件");
        assertFalse(constructed.isRunning(), "未 start 前不应运行");

        for (PolledDirectory each : provider.getNewExtensions(null)) {
            assertNotNull(each, "getNewExtensions 不得返回 null 元素");
        }
    }

    /**
     * 真实事件链路：创建 / 修改 / 删除文件必须分别回调 onCreate / onModify / onDelete，
     * 且回调里的路径指向被操作的文件；停掉后 isRunning 必须为 false。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void watchesCreateModifyAndDeleteOnRealDirectory(@TempDir Path dir) throws Exception {
        DirectoryPollerEnvironment env = new DirectoryPollerEnvironment(
                Set.of(WatcherEvent.CREATE, WatcherEvent.MODIFY, WatcherEvent.DELETE),
                100L, TimeUnit.MILLISECONDS);
        FileSystemPolledDirectory poller = new FileSystemPolledDirectory(dir.toString());
        RecordingListener listener = new RecordingListener();
        poller.addListener(listener);

        try {
            assertFalse(poller.isRunning(), "启动前不应处于运行中");
            poller.start(env);
            assertTrue(poller.isRunning(), "start 后必须处于运行中");

            Path file = dir.resolve("watched.txt");
            Files.writeString(file, "v1", StandardCharsets.UTF_8);
            assertTrue(listener.create.await(15, TimeUnit.SECONDS), "必须收到创建事件");
            assertTrue(listener.lastPath("create").endsWith("watched.txt"),
                    "创建事件路径必须指向被建文件: " + listener.lastPath("create"));

            Files.writeString(file, "v1-changed-longer", StandardCharsets.UTF_8);
            assertTrue(listener.modify.await(15, TimeUnit.SECONDS), "必须收到修改事件");

            Files.delete(file);
            assertTrue(listener.delete.await(15, TimeUnit.SECONDS), "必须收到删除事件");
            assertTrue(listener.lastPath("delete").endsWith("watched.txt"),
                    "删除事件路径必须指向被删文件: " + listener.lastPath("delete"));
        } finally {
            poller.close();
        }

        assertFalse(poller.isRunning(), "close 后必须停止");
        poller.close();
        assertFalse(poller.isRunning(), "重复 close 必须幂等");
    }

    /**
     * 重复启动保护：已在运行时再次 start 不得抛异常、也不得改变运行状态。
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void repeatedStartIsIgnoredWhileRunning(@TempDir Path dir) throws Exception {
        DirectoryPollerEnvironment env = new DirectoryPollerEnvironment(
                Set.of(WatcherEvent.CREATE), 100L, TimeUnit.MILLISECONDS);
        FileSystemPolledDirectory poller = new FileSystemPolledDirectory(dir.toString());
        poller.addListener(new RecordingListener());
        try {
            poller.start(env);
            assertTrue(poller.isRunning());
            poller.start(env);
            assertTrue(poller.isRunning(), "重复 start 仍应保持运行");
        } finally {
            poller.stop();
        }
        assertFalse(poller.isRunning(), "stop 必须停止监听");
    }

    /**
     * 事件过滤：环境只订阅 CREATE 时，修改事件不得回调。
     *
     * <p>用「先创建（必须收到）→ 再修改（不得收到 create 以外的回调）」的时序断言，
     * 避免纯时间等待造成的假红。</p>
     *
     * @param dir 临时目录
     * @throws Exception IO 异常
     */
    @Test
    void environmentFiltersUnsubscribedEvents(@TempDir Path dir) throws Exception {
        DirectoryPollerEnvironment env = new DirectoryPollerEnvironment(
                Set.of(WatcherEvent.CREATE), 100L, TimeUnit.MILLISECONDS);
        FileSystemPolledDirectory poller = new FileSystemPolledDirectory(dir.toString());
        RecordingListener listener = new RecordingListener();
        poller.addListener(listener);
        try {
            poller.start(env);
            Path file = dir.resolve("only-create.txt");
            Files.writeString(file, "v1", StandardCharsets.UTF_8);
            assertTrue(listener.create.await(15, TimeUnit.SECONDS), "CREATE 必须被送达");

            Files.writeString(file, "v1-much-longer-content", StandardCharsets.UTF_8);
            assertFalse(listener.modify.await(2, TimeUnit.SECONDS),
                    "未订阅 MODIFY 时不得回调 onModify");
        } finally {
            poller.close();
        }
    }

    /**
     * 事件观察者与监听器载体。
     */
    private static final class RecordingListener implements PolledListener {

        /**
         * 创建事件计数闩。
         */
        private final CountDownLatch create = new CountDownLatch(1);

        /**
         * 修改事件计数闩。
         */
        private final CountDownLatch modify = new CountDownLatch(1);

        /**
         * 删除事件计数闩。
         */
        private final CountDownLatch delete = new CountDownLatch(1);

        /**
         * 各事件最近一次路径。
         */
        private final Map<String, String> paths = new java.util.concurrent.ConcurrentHashMap<>();

        /**
         * 全部事件流水（用于排查）。
         */
        private final CopyOnWriteArrayList<String> events = new CopyOnWriteArrayList<>();

        @Override
        public void onCreate(WatcherEvent event, EventObserver observer) {
            paths.put("create", String.valueOf(observer.getFullPath()));
            events.add("create:" + observer.getFullPath());
            create.countDown();
        }

        @Override
        public void onModify(WatcherEvent event, EventObserver observer) {
            paths.put("modify", String.valueOf(observer.getFullPath()));
            events.add("modify:" + observer.getFullPath());
            modify.countDown();
        }

        @Override
        public void onDelete(WatcherEvent event, EventObserver observer) {
            paths.put("delete", String.valueOf(observer.getFullPath()));
            events.add("delete:" + observer.getFullPath());
            delete.countDown();
        }

        /**
         * 取某事件最近路径。
         *
         * @param type 事件类型
         * @return 路径
         */
        String lastPath(String type) {
            String path = paths.get(type);
            assertNotNull(path, type + " 事件未记录路径，实际事件: " + events);
            return path;
        }
    }
}
