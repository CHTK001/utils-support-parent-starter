package com.chua.enhance.support.linuxdo.directory;

import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopic;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Linux.do 主题目录轮询门户测试：通过本地 HTTP 服务驱动真实客户端与
 * {@link LinuxDoPolledDirectory}，断言基线、CREATE/MODIFY/DELETE 差异事件与环境配置解析。
 *
 * @author CH
 * @since 4.0.0.51
 */
class LinuxDoPolledDirectoryTest {

    /**
     * 本测试启动的本地服务
     */
    private final List<HttpServer> servers = new ArrayList<>();

    /**
     * 关闭本地服务
     */
    @AfterEach
    void tearDown() {
        for (HttpServer server : servers) {
            server.stop(0);
        }
        servers.clear();
    }

    @Test
    void diffFiresCreateModifyDeleteAgainstBaseline() throws Exception {
        AtomicReference<String> payload = new AtomicReference<>(topicList(
                topic(101, "旧标题", 1, "2026-12-20T01:00:00.000Z"),
                topic(102, "即将消失", 1, "2026-12-20T02:00:00.000Z")));
        AtomicReference<String> lastQuery = new AtomicReference<>();
        HttpServer server = startServer(exchange -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            respond(exchange, 200, payload.get());
        });
        DirectoryPollerEnvironment env = environment(server);
        LinuxDoPolledDirectory poller = new LinuxDoPolledDirectory("latest", env);
        List<CapturedEvent> events = new CopyOnWriteArrayList<>();
        poller.addListener(listener(events));

        poller.start(env, noopExecutor());
        assertTrue(poller.isRunning());
        assertEquals(2, poller.snapshotSize());
        assertTrue(events.isEmpty(), "启动基线不应产生事件");
        assertTrue(lastQuery.get().contains("page=0"), lastQuery.get());

        payload.set(topicList(
                topic(101, "旧标题", 3, "2026-12-21T05:00:00.000Z"),
                topic(103, "新增主题", 1, "2026-12-21T06:00:00.000Z")));
        poller.upgrade();

        assertEquals(3, events.size(), "应产生 CREATE / MODIFY / DELETE 三个事件");
        CapturedEvent created = findEvent(events, WatcherEvent.CREATE, "103");
        assertInstanceOf(LinuxDoTopic.class, created.source());
        assertEquals("新增主题", ((LinuxDoTopic) created.source()).title());
        CapturedEvent modified = findEvent(events, WatcherEvent.MODIFY, "101");
        assertEquals(3, ((LinuxDoTopic) modified.source()).postsCount());
        CapturedEvent deleted = findEvent(events, WatcherEvent.DELETE, "102");
        assertEquals("即将消失", ((LinuxDoTopic) deleted.source()).title());
        assertEquals(2, poller.snapshotSize());

        poller.upgrade();
        assertEquals(3, events.size(), "快照未变化时不应重复派发事件");

        poller.close();
        assertFalse(poller.isRunning());
        assertEquals(0, poller.snapshotSize());
    }

    @Test
    void failedBaselineIsSeededSilentlyByFirstSuccessfulUpgrade() throws Exception {
        AtomicReference<Integer> status = new AtomicReference<>(503);
        AtomicReference<String> payload = new AtomicReference<>(topicList(
                topic(201, "主题一", 1, "2026-12-20T01:00:00.000Z")));
        HttpServer server = startServer(exchange ->
                respond(exchange, status.get(), status.get() == 200 ? payload.get() : "{\"errors\":[\"busy\"]}"));
        DirectoryPollerEnvironment env = environment(server);
        LinuxDoPolledDirectory poller = new LinuxDoPolledDirectory("latest", env);
        List<CapturedEvent> events = new CopyOnWriteArrayList<>();
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        poller.addListener(new PolledListener() {
            @Override
            public void onCreate(WatcherEvent event, EventObserver observer) {
                events.add(new CapturedEvent(event, observer.getTriggerFile(), observer.getSource()));
            }

            @Override
            public void onModify(WatcherEvent event, EventObserver observer) {
                events.add(new CapturedEvent(event, observer.getTriggerFile(), observer.getSource()));
            }

            @Override
            public void onDelete(WatcherEvent event, EventObserver observer) {
                events.add(new CapturedEvent(event, observer.getTriggerFile(), observer.getSource()));
            }

            @Override
            public void onError(WatcherEvent event, EventObserver observer, Throwable error) {
                errors.add(error);
            }
        });

        poller.start(env, noopExecutor());
        assertTrue(poller.isRunning());
        assertEquals(0, poller.snapshotSize());
        assertTrue(events.isEmpty());
        assertFalse(errors.isEmpty(), "基线失败应通过 onError 通知监听器");

        status.set(200);
        poller.upgrade();
        assertTrue(events.isEmpty(), "首次成功轮询应静默建立基线，不应把存量主题报成 CREATE");
        assertEquals(1, poller.snapshotSize());

        payload.set(topicList(
                topic(201, "主题一", 2, "2026-12-21T01:00:00.000Z"),
                topic(202, "主题二", 1, "2026-12-21T02:00:00.000Z")));
        poller.upgrade();
        assertEquals(2, events.size());
        findEvent(events, WatcherEvent.MODIFY, "201");
        findEvent(events, WatcherEvent.CREATE, "202");
        poller.close();
    }

    @Test
    void resolvesCategorySourceAndBuildsCategoryRequest() throws Exception {
        AtomicReference<String> lastPath = new AtomicReference<>();
        AtomicReference<String> lastQuery = new AtomicReference<>();
        HttpServer server = startServer(exchange -> {
            lastPath.set(exchange.getRequestURI().getRawPath());
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            respond(exchange, 200, topicList(topic(401, "分类主题", 1, "2026-12-20T01:00:00.000Z")));
        });
        DirectoryPollerEnvironment env = environment(server);
        env.setProperty("linuxdo.source", "category");
        env.setProperty("linuxdo.categoryId", "4");
        env.setProperty("linuxdo.categorySlug", "dev");
        LinuxDoPolledDirectory poller = new LinuxDoPolledDirectory("logical-path", env);

        poller.start(env, noopExecutor());
        assertEquals("category:dev/4", poller.sourceDescription());
        assertEquals("/c/dev/4.json", lastPath.get());
        assertTrue(lastQuery.get().contains("page=0"), lastQuery.get());
        assertEquals(1, poller.snapshotSize());
        poller.close();
    }

    @Test
    void spiCreatesLinuxdoPolledDirectoryWithListenPathAndEnvironment() throws Exception {
        AtomicReference<String> lastPath = new AtomicReference<>();
        HttpServer server = startServer(exchange -> {
            lastPath.set(exchange.getRequestURI().getRawPath());
            respond(exchange, 200, topicList(topic(501, "精华主题", 1, "2026-12-20T01:00:00.000Z")));
        });
        DirectoryPollerEnvironment env = environment(server);
        PolledDirectory directory = ServiceProvider.of(PolledDirectory.class)
                .getNewExtension("linuxdo", "top:weekly", env);
        assertNotNull(directory);
        assertInstanceOf(LinuxDoPolledDirectory.class, directory);
        LinuxDoPolledDirectory poller = (LinuxDoPolledDirectory) directory;
        try {
            poller.start(env, noopExecutor());
            assertEquals("top:weekly", poller.sourceDescription());
            assertEquals("/top.json", lastPath.get());
            assertEquals(1, poller.snapshotSize());
        } finally {
            poller.close();
        }
    }

    /**
     * 构造测试环境。
     *
     * @param server 本地服务
     * @return 环境
     */
    private static DirectoryPollerEnvironment environment(HttpServer server) {
        DirectoryPollerEnvironment env = new DirectoryPollerEnvironment(
                Set.of(WatcherEvent.CREATE, WatcherEvent.MODIFY, WatcherEvent.DELETE), 3600, TimeUnit.SECONDS);
        env.setProperty("linuxdo.baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
        return env;
    }

    /**
     * 构造不真正调度的执行器（由测试手工驱动 upgrade）。
     *
     * @return 执行器
     */
    private static DirectoryPollerExecutor noopExecutor() {
        return new DirectoryPollerExecutor() {
            @Override
            public void start() {
                // 手工驱动 upgrade
            }

            @Override
            public void close() {
                // 无资源释放
            }
        };
    }

    /**
     * 创建事件收集监听器。
     *
     * @param events 事件容器
     * @return 监听器
     */
    private static PolledListener listener(List<CapturedEvent> events) {
        return new PolledListener() {
            @Override
            public void onCreate(WatcherEvent event, EventObserver observer) {
                events.add(new CapturedEvent(event, observer.getTriggerFile(), observer.getSource()));
            }

            @Override
            public void onModify(WatcherEvent event, EventObserver observer) {
                events.add(new CapturedEvent(event, observer.getTriggerFile(), observer.getSource()));
            }

            @Override
            public void onDelete(WatcherEvent event, EventObserver observer) {
                events.add(new CapturedEvent(event, observer.getTriggerFile(), observer.getSource()));
            }
        };
    }

    /**
     * 查找指定事件。
     *
     * @param events 事件列表
     * @param type   事件类型
     * @param file   触发文件（主题 ID）
     * @return 命中事件
     */
    private static CapturedEvent findEvent(List<CapturedEvent> events, WatcherEvent type, String file) {
        return events.stream()
                .filter(item -> item.event() == type && file.equals(item.triggerFile()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到事件: " + type + " / " + file + "，实际: " + events));
    }

    /**
     * 生成主题列表 JSON。
     *
     * @param topics 主题 JSON 片段
     * @return 列表响应 JSON
     */
    private static String topicList(String... topics) {
        return "{\"topic_list\":{\"per_page\":50,\"topics\":[" + String.join(",", topics) + "]}}";
    }

    /**
     * 生成主题 JSON 片段。
     *
     * @param id              主题 ID
     * @param title           标题
     * @param postsCount      帖子数
     * @param lastPostedAt    最后回复时间
     * @return 主题 JSON
     */
    private static String topic(long id, String title, int postsCount, String lastPostedAt) {
        return "{\"id\":" + id
                + ",\"title\":\"" + title + "\""
                + ",\"slug\":\"topic-" + id + "\""
                + ",\"posts_count\":" + postsCount
                + ",\"reply_count\":" + Math.max(0, postsCount - 1)
                + ",\"highest_post_number\":" + postsCount
                + ",\"created_at\":\"2026-12-20T00:00:00.000Z\""
                + ",\"last_posted_at\":\"" + lastPostedAt + "\""
                + ",\"bumped_at\":\"" + lastPostedAt + "\""
                + ",\"tags\":[\"dev\"]}";
    }

    /**
     * 启动本地 HTTP 服务。
     *
     * @param handler 处理器
     * @return 已启动服务
     * @throws IOException 启动失败
     */
    private HttpServer startServer(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        servers.add(server);
        return server;
    }

    /**
     * 写出响应。
     *
     * @param exchange 交换
     * @param status   状态码
     * @param body     响应体
     * @throws IOException 写出失败
     */
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * 捕获的事件。
     *
     * @param event       事件类型
     * @param triggerFile 主题 ID
     * @param source      事件源
     */
    private record CapturedEvent(WatcherEvent event, String triggerFile, Object source) {
    }
}
