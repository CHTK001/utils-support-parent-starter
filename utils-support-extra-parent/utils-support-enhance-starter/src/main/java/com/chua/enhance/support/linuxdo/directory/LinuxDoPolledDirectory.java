package com.chua.enhance.support.linuxdo.directory;

import com.chua.common.support.lang.directory.EventObserver;
import com.chua.common.support.lang.directory.PolledDirectory;
import com.chua.common.support.lang.directory.PolledDirectorySupport;
import com.chua.common.support.lang.directory.PolledListener;
import com.chua.common.support.lang.directory.WatcherEvent;
import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.lang.directory.executor.VirtualThreadPollerExecutor;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import com.chua.enhance.support.linuxdo.LinuxDoClient;
import com.chua.enhance.support.linuxdo.LinuxDoClientSetting;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopic;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopicList;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Linux.do 主题目录轮询实现（{@link PolledDirectory} SPI，别名 {@code linuxdo}）。
 *
 * <p>把 Linux.do 的主题列表（最新 / 精华 / 热门 / 分类 / 标签 / 过滤表达式 / 搜索）当作
 * 可轮询目录：定时拉取主题快照并与上次对比，向监听器分发 {@link WatcherEvent#CREATE}、
 * {@link WatcherEvent#MODIFY}、{@link WatcherEvent#DELETE} 事件；事件观察者
 * {@link EventObserver#getSource()} 为对应的 {@link LinuxDoTopic}（删除事件为被移除的主题）。</p>
 *
 * <p>快照键为 Linux.do 主题 ID（{@code triggerFile} 即主题 ID 字符串）。启动时先建立基线，
 * 基线建立前不推送任何事件，避免首次启动或网络抖动把全部主题误报成新增；首轮拉取失败时
 * 由下一次成功的 {@link #upgrade()} 静默建立基线。</p>
 *
 * <h2>数据源写法（{@code linuxdo.source} 或 {@code listenPath}）</h2>
 * <ul>
 *   <li>{@code latest} — 最新主题（默认）</li>
 *   <li>{@code top} / {@code top:weekly} — 精华主题，period 支持 daily/weekly/monthly/quarterly/yearly/all</li>
 *   <li>{@code hot} — 热门主题</li>
 *   <li>{@code new} / {@code unread} / {@code unseen} / {@code posted} — 需登录态的列表</li>
 *   <li>{@code category:<id>} 或 {@code category:<slug>/<id>} — 分类主题</li>
 *   <li>{@code tag:<标签>} — 标签过滤（服务端语义同 {@code filter.json?q=tag:<标签>}）</li>
 *   <li>{@code filter:<表达式>} — Discourse filter 表达式，如 {@code order:likes likes-min:10}</li>
 *   <li>{@code search:<关键字>} — 搜索（Linux.do 上全文搜索需要登录态）</li>
 * </ul>
 *
 * <h2>环境配置（{@link DirectoryPollerEnvironment}）</h2>
 * <table>
 *   <caption>配置项</caption>
 *   <tr><th>键</th><th>说明</th><th>默认</th></tr>
 *   <tr><td>{@code linuxdo.source}</td><td>数据源（优先于 listenPath 解析）</td><td>latest</td></tr>
 *   <tr><td>{@code linuxdo.period}</td><td>top 数据源时间范围</td><td>daily</td></tr>
 *   <tr><td>{@code linuxdo.categoryId} / {@code linuxdo.categorySlug}</td><td>分类数据源参数</td><td>空</td></tr>
 *   <tr><td>{@code linuxdo.tag}</td><td>标签数据源参数</td><td>空</td></tr>
 *   <tr><td>{@code linuxdo.query}</td><td>filter/search 数据源参数</td><td>空</td></tr>
 *   <tr><td>{@code linuxdo.pages}</td><td>扫描页数（1~10）</td><td>1</td></tr>
 *   <tr><td>{@code linuxdo.baseUrl}</td><td>站点地址</td><td>{@code https://linux.do}</td></tr>
 *   <tr><td>{@code linuxdo.cookie}</td><td>浏览器 Cookie（建议含 {@code cf_clearance}）</td><td>空</td></tr>
 *   <tr><td>{@code linuxdo.userAgent}</td><td>User-Agent（与 Cookie 的浏览器一致）</td><td>桌面 Chrome UA</td></tr>
 *   <tr><td>{@code linuxdo.userApiKey} / {@code linuxdo.userApiClientId}</td><td>Discourse User API Key</td><td>空</td></tr>
 *   <tr><td>{@code linuxdo.apiKey} / {@code linuxdo.apiUsername}</td><td>站点 API Key</td><td>空</td></tr>
 *   <tr><td>{@code linuxdo.proxyHost} / {@code linuxdo.proxyPort}</td><td>HTTP 代理</td><td>空</td></tr>
 *   <tr><td>{@code linuxdo.connectTimeout} / {@code linuxdo.readTimeout}</td><td>超时（毫秒）</td><td>30000</td></tr>
 * </table>
 *
 * <p>上述键同时兼容不带 {@code linuxdo.} 前缀的写法（例如 {@code source}、{@code cookie}）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("linuxdo")
public class LinuxDoPolledDirectory implements PolledDirectory {

    /**
     * 环境属性前缀
     */
    private static final String PREFIX = "linuxdo.";

    /**
     * 支持的数据源名称
     */
    private static final Set<String> SOURCE_NAMES = Set.of(
            "latest", "top", "hot", "new", "unread", "unseen", "posted",
            "category", "tag", "filter", "search");

    /**
     * 单次轮询最多扫描页数
     */
    private static final int MAX_PAGES = 10;

    /**
     * 默认轮询间隔（秒）
     */
    private static final long DEFAULT_INTERVAL_SECONDS = 60L;

    /**
     * 逻辑监听路径（由上层传入，同时可承载数据源写法）
     */
    private final String listenPath;

    /**
     * 构造期传入的环境（可被 start 参数覆盖）
     */
    private final DirectoryPollerEnvironment environment;

    /**
     * 外部注入的客户端（测试或自定义配置场景）
     */
    private final LinuxDoClient injectedClient;

    /**
     * 当前生效的数据源与客户端
     */
    private volatile QuerySpec spec;

    /**
     * 当前生效的客户端
     */
    private volatile LinuxDoClient client;

    /**
     * 当前生效的环境
     */
    private volatile DirectoryPollerEnvironment activeEnvironment;

    /**
     * 监听器与运行状态支撑件
     */
    private final PolledDirectorySupport support = new PolledDirectorySupport(getClass().getSimpleName());

    /**
     * 主题 ID -> 上次快照主题
     */
    private final Map<Long, LinuxDoTopic> snapshot = new ConcurrentHashMap<>();

    /**
     * 串行化轮询对比，防止执行器与手工调用并发 diff
     */
    private final Object upgradeLock = new Object();

    /**
     * 基线是否已建立
     */
    private volatile boolean baselineReady;

    /**
     * 当前轮询执行器
     */
    private volatile DirectoryPollerExecutor executor;

    /**
     * 构造轮询器。
     *
     * @param listenPath  逻辑监听路径（可写 {@code latest} / {@code top:weekly} / {@code category:12} 等数据源写法）
     * @param environment 环境配置，可为 null
     */
    public LinuxDoPolledDirectory(String listenPath, DirectoryPollerEnvironment environment) {
        this(listenPath, environment, null);
    }

    /**
     * 构造轮询器（外部注入客户端，便于测试或复用已配置客户端）。
     *
     * @param listenPath  逻辑监听路径
     * @param environment 环境配置，可为 null
     * @param client      客户端，可为 null（为空时按环境配置创建）
     */
    public LinuxDoPolledDirectory(String listenPath, DirectoryPollerEnvironment environment,
                                  LinuxDoClient client) {
        this.listenPath = listenPath == null ? "" : listenPath.trim();
        this.environment = environment;
        this.injectedClient = client;
    }

    /**
     * 构造轮询器（默认数据源 latest，环境由 start 提供）。
     *
     * @param listenPath 逻辑监听路径
     */
    public LinuxDoPolledDirectory(String listenPath) {
        this(listenPath, null, null);
    }

    /**
     * 判断是否委托操作系统监听；本实现为定时轮询，返回 false。
     *
     * @return false
     */
    @Override
    public boolean isDelegatedOperatingSystem() {
        return false;
    }

    /**
     * 注册监听器。
     *
     * @param listener 监听器
     */
    @Override
    public void addListener(PolledListener listener) {
        support.addListener(listener);
    }

    /**
     * 移除监听器。
     *
     * @param listener 监听器
     * @return 是否已移除
     */
    public boolean removeListener(PolledListener listener) {
        return support.removeListener(listener);
    }

    /**
     * 启动轮询：初始化数据源与客户端并建立基线快照，随后交由执行器驱动。
     *
     * @param environment 环境配置
     * @param executor    执行器；为 null 时由本类创建 {@link VirtualThreadPollerExecutor}
     */
    @Override
    public void start(DirectoryPollerEnvironment environment, DirectoryPollerExecutor executor) {
        if (!support.markRunning()) {
            log.warn("Linux.do 主题轮询已处于运行状态，忽略重复启动: {}", listenPath);
            return;
        }
        DirectoryPollerEnvironment env = firstNonNull(environment, this.environment, defaultEnvironment());
        this.activeEnvironment = env;
        try {
            this.spec = resolveSpec(env);
            this.client = injectedClient != null ? injectedClient : createClient(env);
        } catch (RuntimeException e) {
            support.markStopped();
            throw e;
        }
        this.baselineReady = false;
        this.snapshot.clear();
        try {
            Map<Long, LinuxDoTopic> baseline = fetchSnapshot();
            synchronized (upgradeLock) {
                snapshot.clear();
                snapshot.putAll(baseline);
                baselineReady = true;
            }
            log.info("Linux.do 主题轮询启动: source={}, topics={}, interval={} {}",
                    spec.describe(), baseline.size(), env.getPollingInterval(), env.getTimeUnit());
        } catch (RuntimeException e) {
            // 基线失败不阻断启动：下一次成功轮询会先静默建立基线，不把存量主题误报成 CREATE
            log.warn("Linux.do 主题轮询基线快照失败，将在首次成功轮询时建立基线: source={}, error={}",
                    spec.describe(), rootMessage(e));
            support.fireError(listenPath, null, e);
        }
        DirectoryPollerExecutor runner = executor != null ? executor : new VirtualThreadPollerExecutor(this, env);
        this.executor = runner;
        runner.start();
    }

    /**
     * 执行一次轮询对比：拉取当前主题快照，与上次快照对比并分发新增、修改、删除事件。
     */
    @Override
    public void upgrade() {
        synchronized (upgradeLock) {
            DirectoryPollerEnvironment env = firstNonNull(activeEnvironment, environment, defaultEnvironment());
            try {
                ensurePrepared(env);
                Map<Long, LinuxDoTopic> current = fetchSnapshot();
                if (!baselineReady) {
                    snapshot.clear();
                    snapshot.putAll(current);
                    baselineReady = true;
                    log.info("Linux.do 主题轮询已静默建立基线: source={}, topics={}", spec.describe(), current.size());
                    return;
                }
                for (Map.Entry<Long, LinuxDoTopic> entry : current.entrySet()) {
                    Long topicId = entry.getKey();
                    LinuxDoTopic now = entry.getValue();
                    LinuxDoTopic before = snapshot.get(topicId);
                    if (before == null) {
                        snapshot.put(topicId, now);
                        fire(WatcherEvent.CREATE, topicId, now, env);
                    } else if (!sameTopic(before, now)) {
                        snapshot.put(topicId, now);
                        fire(WatcherEvent.MODIFY, topicId, now, env);
                    }
                }
                for (Long topicId : Set.copyOf(snapshot.keySet())) {
                    if (!current.containsKey(topicId)) {
                        LinuxDoTopic removed = snapshot.remove(topicId);
                        if (removed != null) {
                            fire(WatcherEvent.DELETE, topicId, removed, env);
                        }
                    }
                }
            } catch (RuntimeException e) {
                // 单轮失败不改快照，避免把远端抖动误报成批量删除
                log.warn("Linux.do 主题轮询失败: source={}, error={}",
                        spec == null ? listenPath : spec.describe(), rootMessage(e));
                support.fireError(listenPath, null, e);
            }
        }
    }

    /**
     * 是否运行中。
     *
     * @return 运行中返回 true
     */
    @Override
    public boolean isRunning() {
        return support.isRunning();
    }

    /**
     * 当前生效的数据源描述（如 {@code latest}、{@code top:weekly}、{@code category:foo/12}）。
     *
     * @return 数据源描述；尚未解析返回 null
     */
    public String sourceDescription() {
        QuerySpec current = spec;
        return current == null ? null : current.describe();
    }

    /**
     * 当前快照中的主题数量。
     *
     * @return 主题数量
     */
    public int snapshotSize() {
        return snapshot.size();
    }

    /**
     * 停止轮询（等价于 {@link #close()}）。
     */
    @Override
    public void stop() {
        close();
    }

    /**
     * 关闭轮询器：停止执行器、清空快照与监听器。
     */
    @Override
    public void close() {
        support.markStopped();
        DirectoryPollerExecutor current = executor;
        executor = null;
        if (current != null) {
            current.close();
        }
        synchronized (upgradeLock) {
            snapshot.clear();
            baselineReady = false;
        }
        support.clearListeners();
        log.info("Linux.do 主题轮询停止: {}", listenPath);
    }

    // ==================== 内部实现 ====================

    /**
     * 懒初始化数据源与客户端（用于未调用 start 直接 upgrade 的场景）。
     *
     * @param env 环境
     */
    private void ensurePrepared(DirectoryPollerEnvironment env) {
        if (spec == null) {
            spec = resolveSpec(env);
        }
        if (client == null) {
            client = injectedClient != null ? injectedClient : createClient(env);
        }
    }

    /**
     * 拉取当前主题快照（按主题 ID 去重）。
     *
     * @return 主题 ID -> 主题
     */
    private Map<Long, LinuxDoTopic> fetchSnapshot() {
        Map<Long, LinuxDoTopic> merged = new LinkedHashMap<>();
        QuerySpec currentSpec = spec;
        LinuxDoClient currentClient = client;
        if (currentSpec == null || currentClient == null) {
            throw new IllegalStateException("Linux.do 轮询器尚未初始化");
        }
        for (int page = 0; page < currentSpec.pages(); page++) {
            PageResult pageResult = fetchPage(currentClient, currentSpec, page);
            List<LinuxDoTopic> topics = pageResult.topics();
            if (topics.isEmpty()) {
                break;
            }
            boolean added = false;
            for (LinuxDoTopic topic : topics) {
                if (topic == null) {
                    continue;
                }
                if (merged.putIfAbsent(topic.id(), topic) == null) {
                    added = true;
                }
            }
            if (!added) {
                break;
            }
            if (pageResult.perPage() > 0 && topics.size() < pageResult.perPage()) {
                break;
            }
        }
        return merged;
    }

    /**
     * 拉取单页主题。
     *
     * @param target      客户端
     * @param currentSpec 数据源
     * @param page        页码（0 开始）
     * @return 当前页主题
     */
    private static PageResult fetchPage(LinuxDoClient target, QuerySpec currentSpec, int page) {
        switch (currentSpec.source()) {
            case "top": {
                LinuxDoTopicList list = target.top(currentSpec.period(), page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "hot": {
                LinuxDoTopicList list = target.hot(page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "new": {
                LinuxDoTopicList list = target.newTopics(page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "unread": {
                LinuxDoTopicList list = target.unread(page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "unseen": {
                LinuxDoTopicList list = target.unseen(page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "posted": {
                LinuxDoTopicList list = target.posted(page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "category": {
                LinuxDoTopicList list = target.category(currentSpec.categoryId(), currentSpec.categorySlug(), page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "tag": {
                LinuxDoTopicList list = target.tag(currentSpec.tag(), page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "filter": {
                LinuxDoTopicList list = target.filter(currentSpec.query(), page);
                return new PageResult(list.topics(), list.perPage());
            }
            case "search": {
                List<LinuxDoTopic> topics = target.search(currentSpec.query(), page + 1).topics();
                return new PageResult(topics, 0);
            }
            case "latest":
            default: {
                LinuxDoTopicList list = target.latest(page);
                return new PageResult(list.topics(), list.perPage());
            }
        }
    }

    /**
     * 分发主题事件。
     *
     * @param event   事件类型
     * @param topicId 主题 ID
     * @param topic   主题
     * @param env     环境
     */
    private void fire(WatcherEvent event, long topicId, LinuxDoTopic topic, DirectoryPollerEnvironment env) {
        String path = eventPath();
        support.fire(path, event, String.valueOf(topicId), env, observer -> {
            observer.setSource(topic);
            observer.setDirectory(false);
        });
    }

    /**
     * 事件观察者中的逻辑路径。
     *
     * @return 逻辑路径
     */
    private String eventPath() {
        if (StringUtils.isNotBlank(listenPath)) {
            return listenPath;
        }
        QuerySpec currentSpec = spec;
        return currentSpec == null ? "linux.do" : currentSpec.describe();
    }

    /**
     * 判断主题快照是否发生变化（忽略 views 等高频噪声字段）。
     *
     * @param before 旧主题
     * @param now    新主题
     * @return 未变化返回 true
     */
    private static boolean sameTopic(LinuxDoTopic before, LinuxDoTopic now) {
        return before.postsCount() == now.postsCount()
                && before.replyCount() == now.replyCount()
                && before.highestPostNumber() == now.highestPostNumber()
                && Objects.equals(before.title(), now.title())
                && Objects.equals(before.lastPostedAt(), now.lastPostedAt())
                && Objects.equals(before.bumpedAt(), now.bumpedAt())
                && Objects.equals(before.categoryId(), now.categoryId())
                && Objects.equals(before.tags(), now.tags())
                && Objects.equals(before.closed(), now.closed())
                && Objects.equals(before.archived(), now.archived())
                && Objects.equals(before.pinned(), now.pinned());
    }

    /**
     * 解析数据源配置。
     *
     * @param env 环境
     * @return 数据源
     */
    private QuerySpec resolveSpec(DirectoryPollerEnvironment env) {
        String sourceText = prop(env, "source");
        if (StringUtils.isBlank(sourceText)) {
            sourceText = sourceFromListenPath(listenPath);
        }
        if (StringUtils.isBlank(sourceText)) {
            sourceText = "latest";
        }
        String normalized = sourceText.trim();
        if (normalized.toLowerCase(Locale.ROOT).endsWith(".json")) {
            normalized = normalized.substring(0, normalized.length() - 5);
        }
        String[] parts = normalized.split(":", 2);
        String source = parts[0].trim().toLowerCase(Locale.ROOT);
        String detail = parts.length > 1 ? parts[1].trim() : "";
        if (!SOURCE_NAMES.contains(source)) {
            throw new IllegalArgumentException("不支持的 Linux.do 数据源: " + source
                    + "，可选值: " + SOURCE_NAMES);
        }

        String period = prop(env, "period");
        Long categoryId = parseLong(prop(env, "categoryId"), null);
        String categorySlug = prop(env, "categorySlug");
        String tag = prop(env, "tag");
        String query = prop(env, "query");

        if ("top".equals(source) && StringUtils.isNotBlank(detail) && StringUtils.isBlank(period)) {
            period = detail;
        }
        if ("category".equals(source) && StringUtils.isNotBlank(detail)) {
            if (detail.contains("/")) {
                String[] segments = detail.split("/");
                if (categorySlug == null && segments.length > 0) {
                    categorySlug = segments[0];
                }
                if (categoryId == null && segments.length > 1) {
                    categoryId = parseLong(segments[segments.length - 1], null);
                }
            } else if (categoryId == null) {
                categoryId = parseLong(detail, null);
            }
        }
        if ("tag".equals(source) && StringUtils.isBlank(tag) && StringUtils.isNotBlank(detail)) {
            tag = detail;
        }
        if (("filter".equals(source) || "search".equals(source))
                && StringUtils.isBlank(query) && StringUtils.isNotBlank(detail)) {
            query = detail;
        }

        if ("category".equals(source) && (categoryId == null || categoryId <= 0)) {
            throw new IllegalArgumentException("category 数据源需要有效分类 ID："
                    + "请设置 linuxdo.categoryId 或使用 listenPath=category:<id> / category:<slug>/<id>");
        }
        if ("tag".equals(source) && StringUtils.isBlank(tag)) {
            throw new IllegalArgumentException("tag 数据源需要标签名：请设置 linuxdo.tag 或 listenPath=tag:<标签>");
        }
        if (("filter".equals(source) || "search".equals(source)) && StringUtils.isBlank(query)) {
            throw new IllegalArgumentException(source + " 数据源需要查询内容：请设置 linuxdo.query 或 listenPath="
                    + source + ":<内容>");
        }
        if ("top".equals(source) && StringUtils.isBlank(period)) {
            period = "daily";
        }
        int pages = parseInt(prop(env, "pages"), 1);
        pages = Math.max(1, Math.min(MAX_PAGES, pages));
        return new QuerySpec(source, period, categoryId, categorySlug, tag, query, pages);
    }

    /**
     * 从 listenPath 中识别数据源写法。
     *
     * @param path 监听路径
     * @return 识别出的数据源文本；未识别返回 null
     */
    private static String sourceFromListenPath(String path) {
        if (StringUtils.isBlank(path)) {
            return null;
        }
        String text = path.trim();
        while (text.startsWith("/")) {
            text = text.substring(1);
        }
        if (text.toLowerCase(Locale.ROOT).endsWith(".json")) {
            text = text.substring(0, text.length() - 5);
        }
        String token = text.split(":", 2)[0].trim().toLowerCase(Locale.ROOT);
        return SOURCE_NAMES.contains(token) ? text : null;
    }

    /**
     * 按环境配置创建 Linux.do 客户端。
     *
     * @param env 环境
     * @return 客户端
     */
    private static LinuxDoClient createClient(DirectoryPollerEnvironment env) {
        LinuxDoClientSetting.Builder builder = LinuxDoClientSetting.builder();
        String baseUrl = prop(env, "baseUrl");
        if (baseUrl != null) {
            builder.baseUrl(baseUrl);
        }
        String cookie = prop(env, "cookie");
        if (cookie != null) {
            builder.cookie(cookie);
        }
        String userAgent = prop(env, "userAgent");
        if (userAgent != null) {
            builder.userAgent(userAgent);
        }
        String userApiKey = prop(env, "userApiKey");
        if (userApiKey != null) {
            builder.userApiKey(userApiKey);
        }
        String userApiClientId = prop(env, "userApiClientId");
        if (userApiClientId != null) {
            builder.userApiClientId(userApiClientId);
        }
        String apiKey = prop(env, "apiKey");
        if (apiKey != null) {
            builder.apiKey(apiKey);
        }
        String apiUsername = prop(env, "apiUsername");
        if (apiUsername != null) {
            builder.apiUsername(apiUsername);
        }
        String proxyHost = prop(env, "proxyHost");
        int proxyPort = parseInt(prop(env, "proxyPort"), 0);
        if (StringUtils.isNotBlank(proxyHost) && proxyPort > 0) {
            builder.proxy(proxyHost, proxyPort);
        }
        long connectTimeout = parseLong(prop(env, "connectTimeout"), 0L);
        if (connectTimeout > 0) {
            builder.connectTimeoutMillis(connectTimeout);
        }
        long readTimeout = parseLong(prop(env, "readTimeout"), 0L);
        if (readTimeout > 0) {
            builder.readTimeoutMillis(readTimeout);
        }
        return LinuxDoClient.create(builder.build());
    }

    /**
     * 读取环境属性：优先 {@code linuxdo.<key>}，其次裸键。
     *
     * @param env 环境
     * @param key 键
     * @return 去空白后的值；不存在返回 null
     */
    private static String prop(DirectoryPollerEnvironment env, String key) {
        if (env == null) {
            return null;
        }
        String value = env.getProperty(PREFIX + key);
        if (StringUtils.isBlank(value)) {
            value = env.getProperty(key);
        }
        return StringUtils.isBlank(value) ? null : value.trim();
    }

    /**
     * 默认环境（60 秒间隔、全部事件）。
     *
     * @return 默认环境
     */
    private static DirectoryPollerEnvironment defaultEnvironment() {
        return new DirectoryPollerEnvironment(Set.of(WatcherEvent.ALL_KIND),
                DEFAULT_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * 取第一个非空对象。
     *
     * @param first  候选一
     * @param second 候选二
     * @param third  候选三
     * @param <T>    类型
     * @return 第一个非空值
     */
    @SafeVarargs
    private static <T> T firstNonNull(T... candidates) {
        for (T candidate : candidates) {
            if (candidate != null) {
                return candidate;
            }
        }
        throw new IllegalStateException("没有可用的环境配置");
    }

    /**
     * 解析 int，失败返回默认值。
     *
     * @param text         文本
     * @param defaultValue 默认值
     * @return 解析结果
     */
    private static int parseInt(String text, int defaultValue) {
        if (StringUtils.isBlank(text)) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 解析 long，失败返回默认值。
     *
     * @param text         文本
     * @param defaultValue 默认值
     * @return 解析结果
     */
    private static Long parseLong(String text, Long defaultValue) {
        if (StringUtils.isBlank(text)) {
            return defaultValue;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 取异常链最底层可读消息。
     *
     * @param error 异常
     * @return 消息
     */
    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    /**
     * 单页拉取结果。
     *
     * @param topics  当前页主题
     * @param perPage 站点声明的每页条数
     */
    private record PageResult(List<LinuxDoTopic> topics, int perPage) {
        /**
         * 紧凑构造器：集合防御性拷贝。
         */
        private PageResult {
            topics = topics == null ? List.of() : List.copyOf(topics);
        }
    }

    /**
     * 数据源描述。
     *
     * @param source       数据源名称
     * @param period       top 时间范围
     * @param categoryId   分类 ID
     * @param categorySlug 分类 slug
     * @param tag          标签
     * @param query        过滤/搜索内容
     * @param pages        扫描页数
     */
    private record QuerySpec(String source, String period, Long categoryId, String categorySlug,
                             String tag, String query, int pages) {

        /**
         * 生成可读数据源描述。
         *
         * @return 描述文本
         */
        private String describe() {
            return switch (source) {
                case "top" -> "top:" + (period == null ? "daily" : period);
                case "category" -> "category:"
                        + (StringUtils.isBlank(categorySlug) ? "" : categorySlug + "/") + categoryId;
                case "tag" -> "tag:" + tag;
                case "filter", "search" -> source + ":" + query;
                default -> source;
            };
        }
    }
}
