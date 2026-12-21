package com.chua.enhance.support.linuxdo;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClientBuilder;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.utils.StringUtils;
import com.chua.enhance.support.linuxdo.model.LinuxDoCategory;
import com.chua.enhance.support.linuxdo.model.LinuxDoCategoryList;
import com.chua.enhance.support.linuxdo.model.LinuxDoCurrentUser;
import com.chua.enhance.support.linuxdo.model.LinuxDoLatestPosts;
import com.chua.enhance.support.linuxdo.model.LinuxDoNotification;
import com.chua.enhance.support.linuxdo.model.LinuxDoNotificationList;
import com.chua.enhance.support.linuxdo.model.LinuxDoPost;
import com.chua.enhance.support.linuxdo.model.LinuxDoSearchResult;
import com.chua.enhance.support.linuxdo.model.LinuxDoSingleUser;
import com.chua.enhance.support.linuxdo.model.LinuxDoTag;
import com.chua.enhance.support.linuxdo.model.LinuxDoTagList;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopic;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopicDetail;
import com.chua.enhance.support.linuxdo.model.LinuxDoTopicList;
import com.chua.enhance.support.linuxdo.model.LinuxDoUser;
import lombok.extern.slf4j.Slf4j;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Linux.do 客户端（基于 Discourse JSON 接口的只读客户端）。
 *
 * <p>封装 linux.do 的公开 JSON 接口，包括主题列表（最新 / 热门 / 精华 / 分类 / 标签过滤）、
 * 主题详情与楼层、分类、标签、搜索、用户、最新帖子流、通知与当前用户。所有请求统一经
 * {@link HttpClientFactory} 发送，支持 Cookie（含 Cloudflare {@code cf_clearance}）、
 * Discourse User API Key 与站点 API Key 三种鉴权形态，以及 HTTP 代理与自定义超时。</p>
 *
 * <p><b>关于 Cloudflare：</b>linux.do 位于 Cloudflare 之后，匿名或裸 HTTP 客户端经常收到
 * {@code HTTP 403/429 + cf-mitigated: challenge}。此时响应会被转换为
 * {@link LinuxDoException}（{@link LinuxDoException#isCloudflareChallenge()} 为 true），
 * 应在 {@link LinuxDoClientSetting} 中配置浏览器 Cookie（含 {@code cf_clearance}）与一致的
 * User-Agent / 出口代理。</p>
 *
 * <p><b>只读：</b>Linux.do 目前仅开放只读 API（发帖/回帖写权限未开放），因此本客户端只实现
 * GET 类只读接口；不提供发帖、回复、点赞等写操作。</p>
 *
 * <p>典型用法：</p>
 * <pre>{@code
 * LinuxDoClientSetting setting = LinuxDoClientSetting.builder()
 *         .cookie("cf_clearance=xxx; _forum_session=yyy")
 *         .build();
 * LinuxDoClient client = LinuxDoClient.create(setting);
 *
 * LinuxDoTopicList latest = client.latest(0);
 * for (LinuxDoTopic topic : latest.topics()) {
 *     System.out.println(topic.id() + " " + topic.title());
 * }
 *
 * LinuxDoTopicDetail topic = client.topic(123456L);
 * System.out.println(topic.posts().size());
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public class LinuxDoClient {

    /**
     * 客户端配置
     */
    private final LinuxDoClientSetting setting;

    /**
     * 构造客户端。
     *
     * @param setting 客户端配置，不能为 null
     */
    public LinuxDoClient(LinuxDoClientSetting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("LinuxDoClientSetting 不能为空");
        }
        this.setting = setting;
    }

    /**
     * 创建客户端。
     *
     * @param setting 客户端配置
     * @return 客户端实例
     */
    public static LinuxDoClient create(LinuxDoClientSetting setting) {
        return new LinuxDoClient(setting);
    }

    /**
     * 使用默认配置创建客户端（匿名访问；实际会被 Cloudflare 挑战）。
     *
     * @return 客户端实例
     */
    public static LinuxDoClient create() {
        return new LinuxDoClient(LinuxDoClientSetting.defaults());
    }

    /**
     * 获取当前客户端配置。
     *
     * @return 客户端配置
     */
    public LinuxDoClientSetting setting() {
        return setting;
    }

    /**
     * 获取站点基础地址。
     *
     * @return 基础地址（不含尾部斜杠）
     */
    public String baseUrl() {
        return setting.baseUrl();
    }

    // ==================== 主题列表 ====================

    /**
     * 查询最新主题列表（{@code /latest.json}）。
     *
     * @param page 页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList latest(int page) {
        return latest(page, null, null);
    }

    /**
     * 查询最新主题列表（{@code /latest.json}），支持排序参数。
     *
     * @param page      页码（从 0 开始）
     * @param order     排序字段（created / activity / views / posts / category / likes / op_likes / posters），可为 null
     * @param ascending 是否升序，可为 null
     * @return 主题列表
     */
    public LinuxDoTopicList latest(int page, String order, Boolean ascending) {
        Map<String, String> query = pageQuery(page);
        if (StringUtils.isNotBlank(order)) {
            query.put("order", order.trim());
        }
        if (ascending != null) {
            query.put("ascending", String.valueOf(ascending));
        }
        return getJson("/latest.json", query, LinuxDoTopicList.class);
    }

    /**
     * 查询精华主题列表（{@code /top.json}）。
     *
     * @param period 时间范围（daily / weekly / monthly / quarterly / yearly / all），可为 null（默认 daily）
     * @param page   页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList top(String period, int page) {
        Map<String, String> query = pageQuery(page);
        query.put("period", StringUtils.isBlank(period) ? TopPeriod.DAILY.value() : period.trim());
        return getJson("/top.json", query, LinuxDoTopicList.class);
    }

    /**
     * 查询精华主题列表（{@code /top.json}）。
     *
     * @param period 时间范围
     * @param page   页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList top(TopPeriod period, int page) {
        return top(period == null ? TopPeriod.DAILY.value() : period.value(), page);
    }

    /**
     * 查询热门主题列表（{@code /hot.json}）。
     *
     * @param page 页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList hot(int page) {
        return getJson("/hot.json", pageQuery(page), LinuxDoTopicList.class);
    }

    /**
     * 查询新创建主题列表（{@code /new.json}，需要登录态）。
     *
     * @param page 页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList newTopics(int page) {
        return getJson("/new.json", pageQuery(page), LinuxDoTopicList.class);
    }

    /**
     * 查询有未读帖子的主题列表（{@code /unread.json}，需要登录态）。
     *
     * @param page 页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList unread(int page) {
        return getJson("/unread.json", pageQuery(page), LinuxDoTopicList.class);
    }

    /**
     * 查询新主题与未读主题列表（{@code /unseen.json}，需要登录态）。
     *
     * @param page 页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList unseen(int page) {
        return getJson("/unseen.json", pageQuery(page), LinuxDoTopicList.class);
    }

    /**
     * 查询我参与的主题列表（{@code /posted.json}，需要登录态）。
     *
     * @param page 页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList posted(int page) {
        return getJson("/posted.json", pageQuery(page), LinuxDoTopicList.class);
    }

    /**
     * 查询分类主题列表（{@code /c/{slug}/{id}.json}；slug 为空时使用 {@code /c/{id}.json}）。
     *
     * @param categoryId 分类 ID
     * @param slug       分类 slug，可为空
     * @param page       页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList category(long categoryId, String slug, int page) {
        String path = StringUtils.isBlank(slug)
                ? "/c/" + categoryId + ".json"
                : "/c/" + encodeSegment(slug) + "/" + categoryId + ".json";
        return getJson(path, pageQuery(page), LinuxDoTopicList.class);
    }

    /**
     * 查询分类主题列表（{@code /c/{id}.json}）。
     *
     * @param categoryId 分类 ID
     * @param page       页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList category(long categoryId, int page) {
        return category(categoryId, null, page);
    }

    /**
     * 按标签查询主题列表。
     *
     * <p>Discourse 的公开标签列表没有稳定的独立 JSON 路由（meta 上 {@code /tag/xxx.json}
     * 返回 404），统一使用 {@code /filter.json?q=tag:<标签>} 语义，与站点前端口径一致。</p>
     *
     * @param tag  标签名
     * @param page 页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList tag(String tag, int page) {
        if (StringUtils.isBlank(tag)) {
            throw new IllegalArgumentException("标签不能为空");
        }
        return filter("tag:" + tag.trim(), page);
    }

    /**
     * 使用过滤表达式查询主题列表（{@code /filter.json?q=...}）。
     *
     * <p>Linux.do 的 filter 接口在匿名下仍支持 {@code tag:}、{@code status:}、{@code order:}、
     * {@code likes-min:} 等非关键词过滤条件。</p>
     *
     * @param query 过滤表达式
     * @param page  页码（从 0 开始）
     * @return 主题列表
     */
    public LinuxDoTopicList filter(String query, int page) {
        if (StringUtils.isBlank(query)) {
            throw new IllegalArgumentException("过滤表达式不能为空");
        }
        Map<String, String> params = pageQuery(page);
        params.put("q", query.trim());
        return getJson("/filter.json", params, LinuxDoTopicList.class);
    }

    /**
     * 搜索主题与帖子（{@code /search.json}；linux.do 上全文搜索需要登录态）。
     *
     * @param query 搜索关键字
     * @param page  页码（从 1 开始，Discourse 搜索页码通常从 1 开始）
     * @return 搜索结果
     */
    public LinuxDoSearchResult search(String query, int page) {
        if (StringUtils.isBlank(query)) {
            throw new IllegalArgumentException("搜索关键字不能为空");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("q", query.trim());
        params.put("page", String.valueOf(Math.max(1, page)));
        return getJson("/search.json", params, LinuxDoSearchResult.class);
    }

    // ==================== 主题详情与帖子 ====================

    /**
     * 查询主题详情（{@code /t/{id}.json}）。
     *
     * @param topicId 主题 ID
     * @return 主题详情（含当前页帖子）
     */
    public LinuxDoTopicDetail topic(long topicId) {
        return topic(topicId, 0, null, false);
    }

    /**
     * 查询主题详情（{@code /t/{id}.json}），支持翻页、定位楼层与包含原始 Markdown。
     *
     * @param topicId    主题 ID
     * @param page       页码（从 1 开始；<=0 时不传）
     * @param postNumber 定位楼层号（可为 null）
     * @param includeRaw 是否要求返回 raw（需要权限）
     * @return 主题详情
     */
    public LinuxDoTopicDetail topic(long topicId, int page, Integer postNumber, boolean includeRaw) {
        Map<String, String> params = new LinkedHashMap<>();
        if (page > 0) {
            params.put("page", String.valueOf(page));
        }
        if (postNumber != null && postNumber > 0) {
            params.put("post_number", String.valueOf(postNumber));
        }
        if (includeRaw) {
            params.put("include_raw", "true");
        }
        return getJson("/t/" + topicId + ".json", params, LinuxDoTopicDetail.class);
    }

    /**
     * 查询单个帖子（{@code /posts/{id}.json}）。
     *
     * @param postId 帖子 ID
     * @return 帖子
     */
    public LinuxDoPost post(long postId) {
        return getJson("/posts/" + postId + ".json", Map.of(), LinuxDoPost.class);
    }

    /**
     * 查询最新帖子流（{@code /posts.json}）。
     *
     * @param before 只取该帖子 ID 之前的帖子（可为 null）
     * @param limit  返回条数（实际以站点为准）
     * @return 最新帖子列表
     */
    public List<LinuxDoPost> latestPosts(Long before, int limit) {
        Map<String, String> params = new LinkedHashMap<>();
        if (before != null && before > 0) {
            params.put("before", String.valueOf(before));
        }
        if (limit > 0) {
            params.put("limit", String.valueOf(limit));
        }
        return getJson("/posts.json", params, LinuxDoLatestPosts.class).latestPosts();
    }

    // ==================== 分类 / 标签 / 用户 / 通知 ====================

    /**
     * 查询全部分类（{@code /categories.json}）。
     *
     * @return 分类列表
     */
    public List<LinuxDoCategory> categories() {
        return getJson("/categories.json", Map.of(), LinuxDoCategoryList.class).categories();
    }

    /**
     * 查询全部标签（{@code /tags.json}）。
     *
     * @return 标签列表
     */
    public List<LinuxDoTag> tags() {
        return getJson("/tags.json", Map.of(), LinuxDoTagList.class).tags();
    }

    /**
     * 查询用户资料（{@code /u/{username}.json}）。
     *
     * @param username 用户名
     * @return 用户信息
     */
    public LinuxDoUser user(String username) {
        if (StringUtils.isBlank(username)) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        LinuxDoSingleUser response = getJson("/u/" + encodeSegment(username.trim()) + ".json",
                Map.of(), LinuxDoSingleUser.class);
        if (response.user() == null) {
            throw new LinuxDoException("Linux.do 用户不存在: " + username);
        }
        return response.user();
    }

    /**
     * 查询当前登录用户（{@code /session/current.json}，需要登录态）。
     *
     * @return 当前用户
     */
    public LinuxDoUser currentUser() {
        LinuxDoCurrentUser response = getJson("/session/current.json", Map.of(), LinuxDoCurrentUser.class);
        if (response.currentUser() == null) {
            throw new LinuxDoException("未获取到 Linux.do 当前登录用户，请检查 Cookie 或 API Key");
        }
        return response.currentUser();
    }

    /**
     * 查询通知列表（{@code /notifications.json}，需要登录态）。
     *
     * @return 通知列表
     */
    public List<LinuxDoNotification> notifications() {
        return getJson("/notifications.json", Map.of(), LinuxDoNotificationList.class).notifications();
    }

    // ==================== 站点地址助手 ====================

    /**
     * 拼接主题访问地址。
     *
     * @param topicId 主题 ID
     * @return 主题地址
     */
    public String topicUrl(long topicId) {
        return setting.baseUrl() + "/t/" + topicId;
    }

    /**
     * 拼接带 slug 的主题访问地址。
     *
     * @param topicId 主题 ID
     * @param slug    主题 slug，可为空
     * @return 主题地址
     */
    public String topicUrl(long topicId, String slug) {
        if (StringUtils.isBlank(slug)) {
            return topicUrl(topicId);
        }
        return setting.baseUrl() + "/t/" + encodeSegment(slug.trim()) + "/" + topicId;
    }

    /**
     * 拼接主题详情地址。
     *
     * @param topic 主题
     * @return 主题地址
     */
    public String topicUrl(LinuxDoTopic topic) {
        return topic == null ? setting.baseUrl() + "/latest" : topicUrl(topic.id(), topic.slug());
    }

    /**
     * 拼接指定楼层地址。
     *
     * @param topicId    主题 ID
     * @param postNumber 楼层号
     * @param slug       主题 slug，可为空
     * @return 楼层地址
     */
    public String topicUrl(long topicId, int postNumber, String slug) {
        return topicUrl(topicId, slug) + "/" + postNumber;
    }

    /**
     * 拼接用户主页地址。
     *
     * @param username 用户名
     * @return 用户主页地址
     */
    public String userUrl(String username) {
        return setting.baseUrl() + "/u/" + encodeSegment(StringUtils.isBlank(username) ? "" : username.trim());
    }

    /**
     * 探测接口可达性（请求一次最新列表）。
     *
     * @return 请求成功返回 true；失败返回 false（异常仅记 debug 日志）
     */
    public boolean probe() {
        try {
            latest(0);
            return true;
        } catch (Exception e) {
            log.debug("Linux.do 接口探测失败: {}", e.getMessage());
            return false;
        }
    }

    // ==================== 内部请求与解析 ====================

    /**
     * 执行 GET 请求并解析 JSON。
     *
     * @param path   请求路径
     * @param params 查询参数
     * @param type   响应类型
     * @param <T>    响应类型
     * @return 解析结果
     */
    private <T> T getJson(String path, Map<String, String> params, Class<T> type) {
        ClientResponse response;
        try {
            response = requestBuilder(path, params).get();
        } catch (RuntimeException e) {
            throw new LinuxDoException("Linux.do 请求失败: " + path + " - " + rootMessage(e), e);
        }
        String body = response.getBodyString();
        int statusCode = response.getStatusCode();
        if (statusCode < 200 || statusCode >= 300) {
            boolean challenge = isCloudflareChallenge(response, body);
            String message = challenge
                    ? "Linux.do 被 Cloudflare 挑战拦截（HTTP " + statusCode
                    + "），请配置包含 cf_clearance 的浏览器 Cookie，并保持 User-Agent 与出口代理一致"
                    : "Linux.do 接口返回 HTTP " + statusCode + "（" + path + "）: " + abbreviate(body);
            throw new LinuxDoException(message, statusCode, abbreviate(body), challenge);
        }
        try {
            return Json.fromJson(body, type);
        } catch (RuntimeException e) {
            throw new LinuxDoException("解析 Linux.do 响应失败（" + path + "）: " + rootMessage(e), e);
        }
    }

    /**
     * 构建带统一请求头、凭证与代理配置的请求构建器。
     *
     * @param path   请求路径
     * @param params 查询参数
     * @return 请求构建器
     */
    private HttpClientBuilder requestBuilder(String path, Map<String, String> params) {
        HttpClientBuilder builder = HttpClientFactory.of(setting.baseUrl())
                .path(path)
                .header("Accept", "application/json")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .header("User-Agent", setting.userAgent())
                .header("X-Requested-With", "XMLHttpRequest")
                .connectTimeout(setting.connectTimeoutMillis())
                .readTimeout(setting.readTimeoutMillis());
        if (StringUtils.isNotBlank(setting.cookie())) {
            builder.header("Cookie", setting.cookie());
        }
        if (StringUtils.isNotBlank(setting.userApiKey())) {
            builder.header("User-Api-Key", setting.userApiKey());
            if (StringUtils.isNotBlank(setting.userApiClientId())) {
                builder.header("User-Api-Client-Id", setting.userApiClientId());
            }
        }
        if (StringUtils.isNotBlank(setting.apiKey())) {
            builder.header("Api-Key", setting.apiKey());
            if (StringUtils.isNotBlank(setting.apiUsername())) {
                builder.header("Api-Username", setting.apiUsername());
            }
        }
        setting.headers().forEach(builder::header);
        if (setting.hasProxy()) {
            builder.proxy(setting.proxyHost(), setting.proxyPort());
        }
        if (params != null) {
            params.forEach((key, value) -> {
                if (key != null && value != null) {
                    builder.query(key, value);
                }
            });
        }
        return builder;
    }

    /**
     * 判断响应是否为 Cloudflare 挑战。
     *
     * @param response HTTP 响应
     * @param body     响应体
     * @return 命中挑战返回 true
     */
    private static boolean isCloudflareChallenge(ClientResponse response, String body) {
        String mitigated = response.getHeader("cf-mitigated");
        if (mitigated != null && mitigated.toLowerCase(Locale.ROOT).contains("challenge")) {
            return true;
        }
        String lower = body == null ? "" : body.toLowerCase(Locale.ROOT);
        if (lower.contains("just a moment") || lower.contains("cf-chl") || lower.contains("__cf_chl")
                || lower.contains("challenge-platform") || lower.contains("cf-mitigated")) {
            return lower.contains("<html") || lower.contains("just a moment") || lower.contains("__cf_chl")
                    || lower.contains("challenge-platform");
        }
        return false;
    }

    /**
     * 构造分页查询参数。
     *
     * @param page 页码（负数归一为 0）
     * @return 可变查询参数
     */
    private static Map<String, String> pageQuery(int page) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("page", String.valueOf(Math.max(0, page)));
        return params;
    }

    /**
     * URL 路径段编码。
     *
     * @param value 原始值
     * @return 编码后的路径段
     */
    private static String encodeSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * 截断响应体用于异常信息。
     *
     * @param body 响应体
     * @return 摘要文本
     */
    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        String plain = body.replaceAll("\\s+", " ").trim();
        return plain.length() <= 300 ? plain : plain.substring(0, 300) + "...";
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
     * 精华列表时间范围。
     *
     * @author CH
     * @since 4.0.0.51
     */
    public enum TopPeriod {
        /**
         * 日榜
         */
        DAILY("daily"),
        /**
         * 周榜
         */
        WEEKLY("weekly"),
        /**
         * 月榜
         */
        MONTHLY("monthly"),
        /**
         * 季榜
         */
        QUARTERLY("quarterly"),
        /**
         * 年榜
         */
        YEARLY("yearly"),
        /**
         * 总榜
         */
        ALL("all");

        /**
         * 接口取值
         */
        private final String value;

        /**
         * 构造枚举。
         *
         * @param value 接口取值
         */
        TopPeriod(String value) {
            this.value = value;
        }

        /**
         * 获取接口取值。
         *
         * @return 接口取值
         */
        public String value() {
            return value;
        }
    }
}
