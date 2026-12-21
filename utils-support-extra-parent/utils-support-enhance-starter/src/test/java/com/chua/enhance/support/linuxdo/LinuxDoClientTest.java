package com.chua.enhance.support.linuxdo;

import com.chua.enhance.support.linuxdo.model.LinuxDoCategory;
import com.chua.enhance.support.linuxdo.model.LinuxDoNotification;
import com.chua.enhance.support.linuxdo.model.LinuxDoPost;
import com.chua.enhance.support.linuxdo.model.LinuxDoSearchResult;
import com.chua.enhance.support.linuxdo.model.LinuxDoTag;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopic;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopicDetail;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopicList;
import com.chua.enhance.support.linuxdo.model.LinuxDoUser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Linux.do 客户端门户测试：使用本地 HTTP 服务模拟 Discourse JSON 接口，
 * 断言真实请求路径、查询参数、鉴权请求头、响应解析与错误语义。
 *
 * @author CH
 * @since 4.0.0.51
 */
class LinuxDoClientTest {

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
    void latestListParsesResponseAndSendsConfiguredHeaders() throws Exception {
        AtomicReference<RecordedRequest> recorded = new AtomicReference<>();
        HttpServer server = startServer(exchange -> {
            recorded.set(RecordedRequest.of(exchange));
            respond(exchange, 200, """
                    {
                      "users": [
                        {"id": 1, "username": "neo", "name": "Neo", "avatar_template": "/u/{size}.png",
                         "trust_level": 4, "moderator": true, "admin": true}
                      ],
                      "topic_list": {
                        "can_create_topic": false,
                        "per_page": 50,
                        "more_topics_url": "/latest?page=1",
                        "top_tags": [{"id": 10, "name": "dev", "slug": "dev"}],
                        "topics": [
                          {
                            "id": 101,
                            "title": "Linux.do 客户端实现",
                            "fancy_title": "Linux.do 客户端实现",
                            "slug": "linuxdo-client",
                            "posts_count": 12,
                            "reply_count": 11,
                            "highest_post_number": 12,
                            "created_at": "2026-12-20T01:00:00.000Z",
                            "last_posted_at": "2026-12-21T02:00:00.000Z",
                            "bumped_at": "2026-12-21T02:00:00.000Z",
                            "category_id": 4,
                            "tags": [
                              {"id": 11, "name": "dev", "slug": "dev"},
                              {"id": 12, "name": "java", "slug": "java"}
                            ],
                            "views": 100,
                            "like_count": 5,
                            "pinned": false,
                            "closed": false,
                            "archived": false,
                            "unseen": false,
                            "last_poster_username": "neo"
                          },
                          {
                            "id": 102,
                            "title": "第二帖",
                            "slug": "second",
                            "posts_count": 1,
                            "reply_count": 0,
                            "highest_post_number": 1,
                            "created_at": "2026-12-21T03:00:00.000Z",
                            "bumped_at": "2026-12-21T03:00:00.000Z",
                            "tags": []
                          }
                        ]
                      }
                    }
                    """);
        });
        LinuxDoClient client = LinuxDoClient.create(LinuxDoClientSetting.builder()
                .baseUrl(baseUrl(server))
                .cookie("cf_clearance=token; _forum_session=sess")
                .userAgent("LinuxDoTestAgent/1.0")
                .userApiKey("user-api-key")
                .userApiClientId("client-id")
                .apiKey("site-api-key")
                .apiUsername("system")
                .connectTimeoutMillis(5000)
                .readTimeoutMillis(5000)
                .build());

        LinuxDoTopicList list = client.latest(2, "activity", true);

        RecordedRequest request = recorded.get();
        assertNotNull(request);
        assertEquals("/latest.json", request.path());
        assertTrue(request.query().contains("page=2"), request.query());
        assertTrue(request.query().contains("order=activity"), request.query());
        assertTrue(request.query().contains("ascending=true"), request.query());
        assertEquals("application/json", request.header("Accept"));
        assertEquals("LinuxDoTestAgent/1.0", request.header("User-Agent"));
        assertEquals("cf_clearance=token; _forum_session=sess", request.header("Cookie"));
        assertEquals("user-api-key", request.header("User-Api-Key"));
        assertEquals("client-id", request.header("User-Api-Client-Id"));
        assertEquals("site-api-key", request.header("Api-Key"));
        assertEquals("system", request.header("Api-Username"));

        assertEquals(50, list.perPage());
        assertTrue(list.hasMore());
        assertEquals(2, list.topics().size());
        LinuxDoTopic first = list.topics().get(0);
        assertEquals(101L, first.id());
        assertEquals("Linux.do 客户端实现", first.title());
        assertEquals("linuxdo-client", first.slug());
        assertEquals(12, first.postsCount());
        assertEquals(11, first.replyCount());
        assertEquals(4L, first.categoryId());
        assertEquals(List.of("dev", "java"), first.tagNames());
        assertEquals(11L, first.tags().get(0).id());
        assertEquals("dev", list.topicList().topTags().get(0).name());
        assertEquals("neo", first.lastPosterUsername());
        assertEquals("2026-12-21T02:00:00.000Z", first.latestActivityAt());
        assertEquals(1, list.users().size());
        assertEquals("Neo", list.users().get(0).displayName());
        assertEquals("/u/64.png", list.users().get(0).avatarPath(64));

        assertEquals(baseUrl(server) + "/t/linuxdo-client/101", client.topicUrl(first));
        assertEquals(baseUrl(server) + "/t/101/12", client.topicUrl(101L, 12, null));
        assertEquals(baseUrl(server) + "/u/neo", client.userUrl("neo"));
    }

    @Test
    void topicDetailParsesPostsAndQueryParameters() throws Exception {
        AtomicReference<RecordedRequest> recorded = new AtomicReference<>();
        HttpServer server = startServer(exchange -> {
            recorded.set(RecordedRequest.of(exchange));
            respond(exchange, 200, """
                    {
                      "id": 123,
                      "title": "主题详情",
                      "fancy_title": "主题详情",
                      "slug": "detail",
                      "posts_count": 3,
                      "reply_count": 2,
                      "like_count": 8,
                      "views": 99,
                      "created_at": "2026-12-20T01:00:00.000Z",
                      "last_posted_at": "2026-12-21T02:00:00.000Z",
                      "bumped_at": "2026-12-21T02:00:00.000Z",
                      "category_id": 7,
                      "tags": {"id": 13, "name": "java", "slug": "java"},
                      "closed": false,
                      "archived": false,
                      "post_stream": {
                        "posts": [
                          {
                            "id": 9001,
                            "topic_id": 123,
                            "post_number": 2,
                            "username": "alice",
                            "raw": "**raw markdown**",
                            "cooked": "<p><strong>raw markdown</strong></p>",
                            "created_at": "2026-12-20T01:01:00.000Z",
                            "reply_to_post_number": 1,
                            "like_count": 3,
                            "yours": false
                          }
                        ],
                        "stream": [9000, 9001, 9002]
                      },
                      "details": {
                        "created_by": {"id": 1, "username": "neo", "name": "Neo"},
                        "last_poster": {"id": 2, "username": "alice", "name": "Alice"},
                        "participants": [{"id": 1, "username": "neo"}]
                      }
                    }
                    """);
        });
        LinuxDoClient client = LinuxDoClient.create(LinuxDoClientSetting.builder()
                .baseUrl(baseUrl(server)).build());

        LinuxDoTopicDetail detail = client.topic(123L, 2, 5, true);

        RecordedRequest request = recorded.get();
        assertEquals("/t/123.json", request.path());
        assertTrue(request.query().contains("page=2"), request.query());
        assertTrue(request.query().contains("post_number=5"), request.query());
        assertTrue(request.query().contains("include_raw=true"), request.query());
        assertEquals("主题详情", detail.title());
        assertEquals(3, detail.postsCount());
        assertEquals(1, detail.posts().size());
        LinuxDoPost post = detail.posts().get(0);
        assertEquals(9001L, post.id());
        assertEquals(123L, post.topicId());
        assertEquals(2, post.postNumber());
        assertEquals("alice", post.username());
        assertEquals("**raw markdown**", post.raw());
        assertEquals("**raw markdown**", post.displayText());
        assertEquals(1, detail.tags().size());
        assertEquals("java", detail.tags().get(0).name());
        assertEquals(1, post.replyToPostNumber());
        assertEquals(List.of(9000L, 9001L, 9002L), detail.postIds());
        assertTrue(detail.hasMorePosts());
        assertEquals("neo", detail.details().createdBy().username());
        assertEquals("Alice", detail.details().lastPoster().displayName());
        assertEquals(1, detail.details().participants().size());
    }

    @Test
    void listCategoriesTagsUsersAndSearchEndpoints() throws Exception {
        List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
        HttpServer server = startServer(exchange -> {
            requests.add(RecordedRequest.of(exchange));
            String path = exchange.getRequestURI().getRawPath();
            switch (path) {
                case "/categories.json" -> respond(exchange, 200, """
                        {"category_list": {"categories": [
                          {"id": 4, "name": "开发调优", "slug": "dev", "color": "0088CC",
                           "text_color": "FFFFFF", "topic_count": 10, "post_count": 20,
                           "description_text": "dev", "read_restricted": false,
                           "subcategory_list": [{"id": 41, "name": "子类", "slug": "sub"}]}
                        ]}}
                        """);
                case "/tags.json" -> respond(exchange, 200, """
                        {"tags": [{"id": 5, "name": "java", "slug": "java", "count": 3, "description": "Java"}]}
                        """);
                case "/u/alice.json" -> respond(exchange, 200, """
                        {"user": {"id": 2, "username": "alice", "name": "Alice", "bio_excerpt": "hi"}}
                        """);
                case "/session/current.json" -> respond(exchange, 200, """
                        {"current_user": {"id": 2, "username": "alice", "name": "Alice"}}
                        """);
                case "/posts.json" -> respond(exchange, 200, """
                        {"latest_posts": [
                          {"id": 501, "topic_id": 101, "topic_title": "T", "post_number": 1,
                           "username": "neo", "raw": "hello", "cooked": "<p>hello</p>"}
                        ]}
                        """);
                case "/notifications.json" -> respond(exchange, 200, """
                        {"notifications": [
                          {"id": 9, "topic_id": 101, "notification_type": 1, "read": false,
                           "post_number": 3, "slug": "client", "data": {"topic_title": "T"}}
                        ]}
                        """);
                case "/filter.json" -> respond(exchange, 200, """
                        {"topic_list": {"per_page": 30, "topics": [{"id": 301, "title": "过滤命中", "tags": ["java"]}]}}
                        """);
                case "/c/dev/4.json" -> respond(exchange, 200, """
                        {"topic_list": {"per_page": 50, "topics": [{"id": 401, "title": "分类命中"}]}}
                        """);
                case "/search.json" -> respond(exchange, 200, """
                        {"posts": [{"id": 601, "topic_id": 101, "post_number": 2, "username": "neo", "blurb": "hit"}],
                         "topics": [{"id": 101, "title": "搜索命中"}],
                         "users": [{"id": 1, "username": "neo"}]}
                        """);
                case "/top.json" -> respond(exchange, 200, """
                        {"topic_list": {"per_page": 50, "topics": [{"id": 701, "title": "精华"}]}}
                        """);
                default -> respond(exchange, 404, "{\"errors\":[\"not found\"]}");
            }
        });
        LinuxDoClient client = LinuxDoClient.create(LinuxDoClientSetting.builder()
                .baseUrl(baseUrl(server)).build());

        List<LinuxDoCategory> categories = client.categories();
        assertEquals(1, categories.size());
        assertEquals("开发调优", categories.get(0).name());
        assertEquals(1, categories.get(0).subcategoryList().size());
        assertEquals(41L, categories.get(0).subcategoryList().get(0).id());

        List<LinuxDoTag> tags = client.tags();
        assertEquals(1, tags.size());
        assertEquals("java", tags.get(0).name());
        assertEquals(3, tags.get(0).topicCount());

        LinuxDoUser user = client.user("alice");
        assertEquals(2L, user.id());
        assertEquals("Alice", user.displayName());
        assertEquals("hi", user.bioExcerpt());

        LinuxDoUser current = client.currentUser();
        assertEquals("alice", current.username());

        List<LinuxDoPost> latestPosts = client.latestPosts(500L, 5);
        assertEquals(1, latestPosts.size());
        assertEquals(501L, latestPosts.get(0).id());
        assertEquals("hello", latestPosts.get(0).raw());

        List<LinuxDoNotification> notifications = client.notifications();
        assertEquals(1, notifications.size());
        assertEquals(101L, notifications.get(0).topicId());
        assertEquals("T", notifications.get(0).data().get("topic_title"));

        LinuxDoTopicList filtered = client.tag("java", 0);
        assertEquals(1, filtered.topics().size());
        assertEquals(301L, filtered.topics().get(0).id());

        LinuxDoTopicList category = client.category(4L, "dev", 0);
        assertEquals(401L, category.topics().get(0).id());

        LinuxDoSearchResult search = client.search("linuxdo", 1);
        assertEquals(1, search.posts().size());
        assertEquals("hit", search.posts().get(0).blurb());
        assertEquals("搜索命中", search.topics().get(0).title());
        assertEquals("neo", search.users().get(0).username());

        LinuxDoTopicList top = client.top(LinuxDoClient.TopPeriod.WEEKLY, 0);
        assertEquals(701L, top.topics().get(0).id());

        RecordedRequest filterRequest = find(requests, "/filter.json");
        assertTrue(filterRequest.query().contains("q=tag%3Ajava"), filterRequest.query());
        RecordedRequest latestPostsRequest = find(requests, "/posts.json");
        assertTrue(latestPostsRequest.query().contains("before=500"), latestPostsRequest.query());
        assertTrue(latestPostsRequest.query().contains("limit=5"), latestPostsRequest.query());
        RecordedRequest searchRequest = find(requests, "/search.json");
        assertTrue(searchRequest.query().contains("q=linuxdo"), searchRequest.query());
        assertTrue(searchRequest.query().contains("page=1"), searchRequest.query());
        RecordedRequest topRequest = find(requests, "/top.json");
        assertTrue(topRequest.query().contains("period=weekly"), topRequest.query());
        RecordedRequest categoryRequest = find(requests, "/c/dev/4.json");
        assertTrue(categoryRequest.query().contains("page=0"), categoryRequest.query());
    }

    @Test
    void cloudflareChallengeIsMappedToReadableException() throws Exception {
        HttpServer server = startServer(exchange -> {
            exchange.getResponseHeaders().add("cf-mitigated", "challenge");
            respond(exchange, 403, "<html><head><title>Just a moment...</title></head></html>");
        });
        LinuxDoClient client = LinuxDoClient.create(LinuxDoClientSetting.builder()
                .baseUrl(baseUrl(server)).build());

        LinuxDoException error = assertThrows(LinuxDoException.class, () -> client.latest(0));
        assertEquals(403, error.getStatusCode());
        assertTrue(error.isCloudflareChallenge());
        assertTrue(error.getMessage().contains("Cloudflare"));
        assertTrue(error.getMessage().contains("cf_clearance"));
        assertFalse(client.probe());
    }

    @Test
    void nonSuccessResponseIsMappedToExceptionWithoutChallengeFlag() throws Exception {
        HttpServer server = startServer(exchange -> respond(exchange, 404,
                "{\"errors\":[\"The requested URL or resource could not be found.\"]}"));
        LinuxDoClient client = LinuxDoClient.create(LinuxDoClientSetting.builder()
                .baseUrl(baseUrl(server)).build());

        LinuxDoException error = assertThrows(LinuxDoException.class, () -> client.currentUser());
        assertEquals(404, error.getStatusCode());
        assertFalse(error.isCloudflareChallenge());
        assertTrue(error.getMessage().contains("HTTP 404"));
        assertTrue(error.getResponseBody().contains("requested URL"));
    }

    /**
     * 按路径查找请求记录。
     *
     * @param requests 请求记录
     * @param path     路径
     * @return 命中的请求
     */
    private static RecordedRequest find(List<RecordedRequest> requests, String path) {
        return requests.stream()
                .filter(item -> path.equals(item.path()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未记录到请求: " + path));
    }

    /**
     * 启动本地 HTTP 服务。
     *
     * @param handler 请求处理器
     * @return 已启动的服务
     * @throws IOException 启动失败
     */
    private HttpServer startServer(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        servers.add(server);
        return server;
    }

    /**
     * 获取本地服务基础地址。
     *
     * @param server 服务
     * @return 基础地址
     */
    private static String baseUrl(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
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
     * 记录的请求信息。
     *
     * @param path    路径
     * @param query   原始查询串
     * @param headers 请求头（小写键）
     */
    private record RecordedRequest(String path, String query, Map<String, String> headers) {

        /**
         * 从交换对象提取请求信息。
         *
         * @param exchange 交换
         * @return 请求记录
         */
        private static RecordedRequest of(HttpExchange exchange) {
            Map<String, String> headers = new java.util.LinkedHashMap<>();
            Headers source = exchange.getRequestHeaders();
            for (Map.Entry<String, List<String>> entry : source.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                    headers.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue().get(0));
                }
            }
            String query = exchange.getRequestURI().getRawQuery();
            return new RecordedRequest(exchange.getRequestURI().getRawPath(),
                    query == null ? "" : query, headers);
        }

        /**
         * 忽略大小写读取请求头。
         *
         * @param name 头名称
         * @return 头值
         */
        private String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }
}
