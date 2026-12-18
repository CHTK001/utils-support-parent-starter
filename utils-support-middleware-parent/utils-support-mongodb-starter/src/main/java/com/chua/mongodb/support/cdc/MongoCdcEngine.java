package com.chua.mongodb.support.cdc;

import com.chua.common.support.lang.datasource.engine.cdc.CdcCapability;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.lang.datasource.engine.cdc.CdcHandler;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoChangeStreamCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.changestream.ChangeStreamDocument;
import com.mongodb.client.model.changestream.FullDocument;
import com.mongodb.client.model.changestream.FullDocumentBeforeChange;
import com.mongodb.client.model.changestream.OperationType;
import lombok.extern.slf4j.Slf4j;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * MongoDB 的 {@link CdcEngine} 实现：官方驱动的 change stream（SPI 别名 {@code mongodb}）。
 *
 * <h2>前置条件</h2>
 * <ul>
 *   <li>服务端必须是<b>副本集</b>或<b>分片集群</b>（单机 {@code mongod} 不支持 change stream）；
 *       {@link #probe} 用 {@code hello} 的 {@code setName} / {@code msg=isdbgrid} 判定，单机返回不可用并给原因；</li>
 *   <li>账号需要目标库的 {@code find} 与 {@code changeStream} 权限；</li>
 *   <li>不带 {@code mongodb.before} 参数时只取 change stream 的 {@code documentKey} 作为 {@code before}：
 *       UPDATE/DELETE 的旧像在 MongoDB 里只有开了 pre/post images 才拿得到，
 *       而按主键删除/重写的消费口径只需要主键列，够用且不依赖服务端版本。</li>
 * </ul>
 *
 * <h2>位点</h2>
 * <p>{@link #position()} 是 change stream 的 resume token（JSON），可原样作为 {@code fromPosition} 回传续读；
 * 更新发生在事件成功回调之后，回调抛异常时位点不推进（至少一次语义）。</p>
 *
 * <h2>连接串</h2>
 * <p>{@code mongodb://user:pass@host:27017/db?authSource=admin} 或 {@code mongodb+srv://...}；
 * 账号口令也可由参数单独传入（连接串无凭据时使用）。库名取连接串里的库，缺省 {@code admin}；
 * {@code tables} 支持裸集合名或 {@code 库.集合}（多库时各库分别起一个 change stream）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("mongodb")
public class MongoCdcEngine implements CdcEngine {

    /** SPI 别名（与 {@code MongoManageProvider} 一致，用 mongodb 而不是 mongo）。 */
    public static final String SPI_NAME = "mongodb";

    /** 捕获方式标识。 */
    public static final String KIND = "mongodb-change-stream";

    /** 探测等待副本集选主的上限（毫秒）。 */
    private static final int PROBE_SERVER_SELECTION_MILLIS = 5000;

    private volatile MongoClient client;

    private volatile Thread worker;

    private volatile boolean running;

    private final AtomicReference<String> position = new AtomicReference<>();

    private final List<MongoChangeStreamCursor<ChangeStreamDocument<Document>>> cursors = new ArrayList<>();

    private volatile Consumer<Throwable> failureListener;

    private volatile Throwable failure;

    /** 是否请求 pre-image（{@code mongodb.before=when_available|required}）；默认不请求，避免旧版本服务端拒绝未知选项。 */
    private volatile FullDocumentBeforeChange beforeImage = null;

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public boolean supports(String protocol) {
        if (protocol == null) {
            return false;
        }
        String normalized = protocol.trim().toLowerCase(Locale.ROOT);
        return "mongodb".equals(normalized) || "mongo".equals(normalized);
    }

    /**
     * 注册失败回调（订阅线程内部异常时通知宿主）。
     *
     * @param listener 回调，可为 null
     */
    public void onFailure(Consumer<Throwable> listener) {
        this.failureListener = listener;
    }

    /**
     * 最近一次订阅线程的失败原因。
     *
     * @return 异常，未失败时返回 null
     */
    public Throwable failure() {
        return failure;
    }

    @Override
    public CdcCapability probe(String jdbcUrl, String username, String password, Map<String, Object> options) {
        List<CdcCapability.Check> checks = new ArrayList<>();
        String url;
        try {
            url = normalizeUrl(jdbcUrl);
        } catch (RuntimeException e) {
            return CdcCapability.unavailable("连接串不可解析: " + jdbcUrl,
                    List.of(String.valueOf(e.getMessage())),
                    List.of("传入 mongodb://host:27017/db 或 mongodb+srv://... 形态的连接串"),
                    List.of());
        }
        try (MongoClient probeClient = MongoClients.create(settings(url, username, password,
                PROBE_SERVER_SELECTION_MILLIS))) {
            Document hello = probeClient.getDatabase("admin").runCommand(new Document("hello", 1));
            boolean sharded = "isdbgrid".equalsIgnoreCase(hello.getString("msg"));
            String setName = hello.getString("setName");
            boolean replicaSet = !StringUtils.isEmpty(setName);
            boolean primary = Boolean.TRUE.equals(hello.getBoolean("isWritablePrimary", false));
            checks.add(new CdcCapability.Check("topology", replicaSet || sharded,
                    sharded ? "sharded-cluster" : (replicaSet ? "replica-set:" + setName : "standalone"),
                    "replica-set 或 sharded-cluster"));
            checks.add(new CdcCapability.Check("writable-primary", primary || sharded,
                    String.valueOf(hello.get("isWritablePrimary")), "true（或经 mongos 连接）"));
            if (!replicaSet && !sharded) {
                return CdcCapability.unavailable("单机 mongod 不支持 change stream",
                        List.of("hello 未返回 setName，也不是 mongos（msg=isdbgrid）"),
                        List.of("以 --replSet 启动副本集，或连接分片集群的 mongos"),
                        checks);
            }
            if (!primary && !sharded) {
                return CdcCapability.unavailable("当前节点不是可写主节点",
                        List.of("hello.isWritablePrimary=false（连到了从节点）"),
                        List.of("把连接地址指向主节点，或用 replicaSet= 让驱动自动发现主节点"),
                        checks);
            }
            return CdcCapability.available(KIND, "副本集/分片集群已就绪，change stream 可用", checks);
        } catch (Exception e) {
            return CdcCapability.unavailable("无法建立连接，CDC 可用性未知",
                    List.of(String.valueOf(e.getMessage())),
                    List.of("先确认服务端可达、账号口令正确，再重新探测"),
                    checks);
        }
    }

    @Override
    public synchronized void subscribe(String jdbcUrl, String username, String password,
                                       Set<String> tables, String fromPosition, CdcHandler handler) throws Exception {
        if (handler == null) {
            throw new IllegalArgumentException("事件回调不能为空");
        }
        stop();
        String url = normalizeUrl(jdbcUrl);
        ConnectionString connectionString = new ConnectionString(url);
        MongoClient created = MongoClients.create(settings(url, username, password, 0));
        this.client = created;
        String defaultDatabase = databaseOf(connectionString);
        Map<String, Set<String>> namespaces = namespacesOf(tables, defaultDatabase);
        try {
            for (Map.Entry<String, Set<String>> entry : namespaces.entrySet()) {
                cursors.add(openCursor(created, entry.getKey(), entry.getValue(), fromPosition));
            }
        } catch (Exception e) {
            closeQuietly(created);
            this.client = null;
            cursors.clear();
            throw new IllegalStateException("启动 MongoDB change stream 失败: " + e.getMessage(), e);
        }
        running = true;
        failure = null;
        Thread thread = new Thread(() -> loop(handler), "mongodb-cdc-" + defaultDatabase);
        thread.setDaemon(true);
        worker = thread;
        thread.start();
        log.info("[mongodb-cdc] 已启动: databases={}, from={}", namespaces.keySet(),
                StringUtils.isEmpty(fromPosition) ? "now" : "resume-token");
    }

    /**
     * 打开一个 change stream 游标。
     *
     * @param created       客户端
     * @param database      库名
     * @param collections   集合名集合（空表示整库）
     * @param fromPosition  续读 token，可为空
     * @return 游标
     */
    private MongoChangeStreamCursor<ChangeStreamDocument<Document>> openCursor(MongoClient created, String database,
                                                                              Set<String> collections,
                                                                              String fromPosition) {
        MongoDatabase db = created.getDatabase(database);
        List<Bson> pipeline = new ArrayList<>();
        if (collections != null && !collections.isEmpty()) {
            pipeline.add(Aggregates.match(Filters.in("ns.coll", new ArrayList<>(collections))));
        }
        var iterable = db.watch(pipeline, Document.class)
                .fullDocument(FullDocument.UPDATE_LOOKUP)
                .maxAwaitTime(1, TimeUnit.SECONDS);
        if (beforeImage != null) {
            iterable = iterable.fullDocumentBeforeChange(beforeImage);
        }
        if (!StringUtils.isEmpty(fromPosition)) {
            iterable = iterable.resumeAfter(BsonDocument.parse(fromPosition));
        }
        return iterable.cursor();
    }

    /**
     * 订阅线程：轮询各游标的新事件。
     *
     * @param handler 事件回调
     */
    private void loop(CdcHandler handler) {
        while (running) {
            boolean any = false;
            for (MongoChangeStreamCursor<ChangeStreamDocument<Document>> cursor : cursors) {
                ChangeStreamDocument<Document> change;
                try {
                    change = cursor.tryNext();
                } catch (Exception e) {
                    if (!running) {
                        return;
                    }
                    failure = e;
                    running = false;
                    log.error("[mongodb-cdc] change stream 读取失败: {}", e.getMessage(), e);
                    notifyFailure(e);
                    return;
                }
                if (change == null) {
                    continue;
                }
                any = true;
                CdcEvent event = toEvent(change);
                if (event == null) {
                    continue;
                }
                try {
                    handler.handle(event);
                } catch (Exception e) {
                    failure = e;
                    running = false;
                    log.error("[mongodb-cdc] 事件回调失败 table={}: {}", event.table(), e.getMessage(), e);
                    notifyFailure(e);
                    return;
                }
                BsonDocument token = change.getResumeToken();
                if (token != null) {
                    position.set(token.toJson());
                }
            }
            if (!any) {
                sleepQuietly(200L);
            }
        }
    }

    /**
     * change stream 事件 → 归一化 {@link CdcEvent}。
     *
     * @param change 变更文档
     * @return 事件；drop/rename/invalidate 等非行变更返回 null
     */
    private CdcEvent toEvent(ChangeStreamDocument<Document> change) {
        OperationType type = change.getOperationType();
        String op = switch (type) {
            case INSERT -> "INSERT";
            case UPDATE, REPLACE -> "UPDATE";
            case DELETE -> "DELETE";
            default -> null;
        };
        if (op == null) {
            log.debug("[mongodb-cdc] 跳过非行变更: {}", type);
            return null;
        }
        String database = change.getNamespace() == null ? "" : change.getNamespace().getDatabaseName();
        String table = change.getNamespace() == null ? "" : change.getNamespace().getCollectionName();
        Map<String, Object> after = toMap(change.getFullDocument());
        Map<String, Object> before = toMap(change.getFullDocumentBeforeChange());
        if (before.isEmpty()) {
            before = toMap(change.getDocumentKey());
        }
        if ("UPDATE".equals(op) && after.isEmpty()) {
            // fullDocument 可能在更新后立即被删，此时没有新像；按删除前像语义不成立，跳过并留日志
            log.debug("[mongodb-cdc] UPDATE 缺少 fullDocument，跳过: {}.{}", database, table);
            return null;
        }
        String raw = after.isEmpty() ? jsonOf(before) : jsonOf(after);
        return new CdcEvent(op, database, table, before, after, System.currentTimeMillis(), raw);
    }

    /**
     * 文档转 Map（保留驱动给的原生类型，不在这里做字符串化）。
     *
     * @param document 文档（{@link Document} 或 {@link BsonDocument}，可为 null）
     * @return 键值对，空文档返回空 Map
     */
    private static Map<String, Object> toMap(Object document) {
        if (document == null) {
            return Map.of();
        }
        if (document instanceof Document doc) {
            return doc.isEmpty() ? Map.of() : new LinkedHashMap<>(doc);
        }
        if (document instanceof BsonDocument bson) {
            if (bson.isEmpty()) {
                return Map.of();
            }
            // documentKey / fullDocumentBeforeChange 是 BsonDocument，转成 Document 后与 fullDocument 同口径
            return new LinkedHashMap<>(Document.parse(bson.toJson()));
        }
        return Map.of();
    }

    /**
     * BsonDocument 转 Map（driver 的「变更前影像」给的是 BsonDocument，不是 Document）。
     *
     * <p>按 extended JSON 往返一次，保证下游拿到普通 Java 值（字符串 / 数字 / Document 等），
     * 而不是 {@code BsonValue} 包装。</p>
     *
     * @param document 文档
     * @return 键值对，空文档返回空 Map
     */
    private static Map<String, Object> toMap(BsonDocument document) {
        if (document == null || document.isEmpty()) {
            return Map.of();
        }
        return new LinkedHashMap<>(Document.parse(document.toJson()));
    }

    /**
     * 文档转 JSON 文本（原始事件留档）。
     *
     * @param data 文档
     * @return JSON
     */
    private static String jsonOf(Map<String, Object> data) {
        try {
            return new Document(data).toJson();
        } catch (RuntimeException e) {
            return String.valueOf(data);
        }
    }

    /**
     * 设置是否请求 pre-image（{@code mongodb.before}）。
     *
     * <p>服务端需 MongoDB 6.0+ 且集合开启 {@code changeStreamPreAndPostImages}；
     * 默认不请求（旧版本服务端会拒绝未知选项），此时 UPDATE/DELETE 的 {@code before} 只有主键列。</p>
     *
     * @param mode {@code required} / {@code when_available} / 其它值表示关闭
     */
    public void setBeforeImage(String mode) {
        beforeImage = switch (mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT)) {
            case "required" -> FullDocumentBeforeChange.REQUIRED;
            case "when_available", "whenavailable" -> FullDocumentBeforeChange.WHEN_AVAILABLE;
            default -> null;
        };
    }

    /**
     * 归一连接串：允许只写 {@code host:port/db}（补 {@code mongodb://}）。
     *
     * @param url 原始地址
     * @return 带协议的连接串
     */
    private static String normalizeUrl(String url) {
        if (StringUtils.isEmpty(url)) {
            throw new IllegalArgumentException("MongoDB 连接串不能为空");
        }
        String trimmed = url.trim();
        if (trimmed.startsWith("jdbc:")) {
            trimmed = trimmed.substring(5);
        }
        if (!trimmed.startsWith("mongodb://") && !trimmed.startsWith("mongodb+srv://")) {
            return "mongodb://" + trimmed;
        }
        return trimmed;
    }

    /**
     * 构造客户端设置（连接串 + 可选显式凭据 + 选主超时）。
     *
     * @param url                  连接串
     * @param username             账号，可为空
     * @param password             口令，可为空
     * @param serverSelectionMillis 选主超时（毫秒），0 表示用驱动默认
     * @return 客户端设置
     */
    private static MongoClientSettings settings(String url, String username, String password,
                                               int serverSelectionMillis) {
        ConnectionString connectionString = new ConnectionString(url);
        MongoClientSettings.Builder builder = MongoClientSettings.builder().applyConnectionString(connectionString);
        if (connectionString.getCredential() == null && !StringUtils.isEmpty(username)) {
            String authSource = StringUtils.isEmpty(connectionString.getDatabase())
                    ? "admin" : connectionString.getDatabase();
            builder.credential(MongoCredential.createCredential(username, authSource,
                    (password == null ? "" : password).toCharArray()));
        }
        if (serverSelectionMillis > 0) {
            builder.applyToClusterSettings(s -> s.serverSelectionTimeout(serverSelectionMillis, TimeUnit.MILLISECONDS));
        }
        return builder.build();
    }

    /**
     * 取连接串里的库名。
     *
     * @param connectionString 连接串
     * @return 库名，缺省 admin
     */
    private static String databaseOf(ConnectionString connectionString) {
        return StringUtils.isEmpty(connectionString.getDatabase()) ? "admin" : connectionString.getDatabase();
    }

    /**
     * 归一订阅范围：库 → 集合集合（集合为空表示整库）。
     *
     * @param tables          调用方给的表集合，元素可为裸集合名或 {@code 库.集合}
     * @param defaultDatabase 连接串里的库
     * @return 库 → 集合
     */
    private static Map<String, Set<String>> namespacesOf(Set<String> tables, String defaultDatabase) {
        Map<String, Set<String>> result = new LinkedHashMap<>();
        if (tables == null || tables.isEmpty()) {
            result.put(defaultDatabase, new LinkedHashSet<>());
            return result;
        }
        for (String table : tables) {
            if (StringUtils.isEmpty(table)) {
                continue;
            }
            String trimmed = table.trim();
            int dot = trimmed.indexOf('.');
            if (dot > 0) {
                result.computeIfAbsent(trimmed.substring(0, dot), k -> new LinkedHashSet<>())
                        .add(trimmed.substring(dot + 1));
            } else {
                result.computeIfAbsent(defaultDatabase, k -> new LinkedHashSet<>()).add(trimmed);
            }
        }
        if (result.isEmpty()) {
            result.put(defaultDatabase, new LinkedHashSet<>());
        }
        return result;
    }

    /**
     * 通知宿主订阅线程失败。
     *
     * @param error 异常
     */
    private void notifyFailure(Throwable error) {
        Consumer<Throwable> listener = failureListener;
        if (listener == null) {
            return;
        }
        try {
            listener.accept(error);
        } catch (Exception e) {
            log.warn("[mongodb-cdc] 失败回调抛出异常: {}", e.getMessage());
        }
    }

    /**
     * 可中断休眠。
     *
     * @param millis 毫秒
     */
    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        Thread thread = worker;
        worker = null;
        for (MongoChangeStreamCursor<ChangeStreamDocument<Document>> cursor : new ArrayList<>(cursors)) {
            try {
                cursor.close();
            } catch (RuntimeException e) {
                log.debug("[mongodb-cdc] 关闭游标失败: {}", e.getMessage());
            }
        }
        cursors.clear();
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(3000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        MongoClient current = client;
        client = null;
        closeQuietly(current);
    }

    /**
     * 静默关闭客户端。
     *
     * @param target 客户端，可为 null
     */
    private static void closeQuietly(MongoClient target) {
        if (target == null) {
            return;
        }
        try {
            target.close();
        } catch (RuntimeException e) {
            log.debug("[mongodb-cdc] 关闭客户端失败: {}", e.getMessage());
        }
    }

    @Override
    public String position() {
        return position.get();
    }
}
