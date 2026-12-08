package com.chua.common.support.datasearch.emoji.spi.impl;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.datasearch.emoji.model.EmojiInfo;
import com.chua.common.support.datasearch.emoji.spi.EmojiProvider;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.spi.annotations.Spi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chua.common.support.utils.StringUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;

/**
 * 基于 memecub.com 的表情包提供器。
 *
 * <p>数据源：<a href="https://memecub.com">memecub.com</a>，
 * 检索接口 {@code /api/v1/search?q={关键词}&offset={偏移}&limit={条数}}，
 * 返回 JSON（{@code data} 数组 + {@code total} 总数），
 * 解析标题、原图 / 缩略图地址、详情页地址与版权信息。</p>
 *
 * <p>鉴权口径：优先取系统属性 {@code -Dmemecub.api.key}，其次取环境变量
 * {@code MEMECUB_API_KEY}；两者都未配置时仍然真实调用（走每 IP 每日 20 次的免费体验额度），
 * 不返回假数据。配置 Key 后按官方计费口径扣减额度。</p>
 *
 * <p>额度边界：HTTP 402（额度不足）与 HTTP 429（限流 / 免费额度用完）统一按
 * 「本页无结果」返回空列表，不重试、不循环，且不写缓存（避免把「没额度」固化下来）。</p>
 *
 * <p>缓存口径：按「关键词 + 页码」缓存整页结果，上限 128 页，超出先清空再写入；
 * 命中缓存不再请求接口（不重复计费）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("memecub")
@Slf4j
public class MemecubEmojiProvider implements EmojiProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 站点基础地址
     */
    private static final String BASE_URL = "https://memecub.com";

    /**
     * 检索接口路径
     */
    private static final String SEARCH_PATH = "/api/v1/search";

    /**
     * 每页条数（接口侧分页）
     */
    private static final int PAGE_SIZE = 20;

    /**
     * 缓存页数上限（超出先清空再写入）
     */
    private static final int CACHE_MAX_SIZE = 128;

    /**
     * 模拟浏览器的 User-Agent
     */
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    /**
     * 系统属性名：memecub API Key
     */
    private static final String PROP_API_KEY = "memecub.api.key";

    /**
     * 环境变量名：memecub API Key
     */
    private static final String ENV_API_KEY = "MEMECUB_API_KEY";

    /**
     * 关键词结果缓存（关键词 + 页码 → 整页结果，访问序 LRU，容量受限）
     */
    private final Map<String, List<EmojiInfo>> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<EmojiInfo>> eldest) {
                    return size() > CACHE_MAX_SIZE;
                }
            });

    /**
     * 名称
     */
    @Override
    public String name() {
        return "memecub";
    }

    /**
     * 搜索
     */
    @Override
    public List<EmojiInfo> search(String keyword, int page) {
        if (StringUtils.isBlank(keyword)) {
            return Collections.emptyList();
        }
        int normalizedPage = page < 1 ? 1 : page;
        String key = keyword.trim() + "#" + normalizedPage;
        List<EmojiInfo> cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        List<EmojiInfo> result = fetchPage(keyword.trim(), normalizedPage);
        if (result.isEmpty() && lastQuotaExhausted) {
            // 额度边界（402/429）不写缓存，避免把「没额度」固化
            return result;
        }
        if (cache.size() >= CACHE_MAX_SIZE) {
            cache.clear();
        }
        cache.put(key, result);
        return result;
    }

    /**
     * 请求接口并解析一页结果。
     *
     * @param keyword 关键词
     * @param page    页码（从 1 开始）
     * @return 表情包列表；额度不足 / 限流 / 网络失败返回空列表
     */
    private List<EmojiInfo> fetchPage(String keyword, int page) {
        String apiKey = resolveApiKey();
        String url = BASE_URL + SEARCH_PATH + "?q=" + encode(keyword)
                + "&offset=" + (page - 1) * PAGE_SIZE + "&limit=" + PAGE_SIZE;
        lastQuotaExhausted = false;
        try {
            ClientResponse response = HttpClientFactory.of(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .get();
            int status = response.getStatusCode();
            if (status == 402 || status == 429) {
                lastQuotaExhausted = true;
                log.warn("[memecub] 额度边界: status={}, keyword={}, page={}", status, keyword, page);
                return Collections.emptyList();
            }
            if (!response.isSuccess() || response.getBodyString() == null) {
                log.warn("[memecub] 请求失败: status={}, url={}", status, url);
                return Collections.emptyList();
            }
            return parseItems(response.getBodyString());
        } catch (Exception e) {
            log.warn("[memecub] 请求异常: url={}, msg={}", url, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    /**
     * 解析响应 JSON 的 {@code data} 数组。
     *
     * @param body 响应体
     * @return 表情包列表；解析失败返回空列表
     */
    private List<EmojiInfo> parseItems(String body) {
        List<EmojiInfo> result = Wraps.list();
        try {
            JsonNode data = MAPPER.readTree(body).path("data");
            if (!data.isArray()) {
                return result;
            }
            for (JsonNode node : data) {
                EmojiInfo info = parseItem(node);
                if (info != null) {
                    result.add(info);
                }
            }
        } catch (Exception e) {
            log.warn("[memecub] 解析响应失败: msg={}", e.getMessage(), e);
        }
        return result;
    }

    /**
     * 解析单条结果。
     *
     * @param node 条目节点
     * @return 表情包信息；条目无效时返回 空
     */
    private EmojiInfo parseItem(JsonNode node) {
        String imageUrl = text(node.path("url"));
        if (StringUtils.isBlank(imageUrl)) {
            return null;
        }
        String thumbUrl = text(node.path("thumb_url"));
        String detailUrl = text(node.path("page_url"));
        List<String> tags = Wraps.list();
        String licenseCode = text(node.path("license").path("code"));
        if (StringUtils.isNotBlank(licenseCode)) {
            tags.add(licenseCode);
        }
        String attribution = text(node.path("attribution"));
        if (StringUtils.isNotBlank(attribution)) {
            tags.add(attribution);
        }
        if (node.path("license").path("commercial_use").asBoolean(false)) {
            tags.add("可商用");
        }
        return new EmojiInfo(text(node.path("id")), text(node.path("title")), imageUrl,
                StringUtils.isBlank(thumbUrl) ? imageUrl : thumbUrl, detailUrl, name(), tags);
    }

    /**
     * 解析 API Key：系统属性优先，其次环境变量；都未配置返回空串（走免费额度）。
     *
     * @return API Key，可为空串
     */
    private static String resolveApiKey() {
        String key = System.getProperty(PROP_API_KEY);
        if (StringUtils.isBlank(key)) {
            key = System.getenv(ENV_API_KEY);
        }
        return key == null ? "" : key.trim();
    }

    /**
     * 读取文本节点。
     *
     * @param node 文本节点
     * @return 文本；缺失返回 空
     */
    private static String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText();
        return StringUtils.isBlank(value) ? null : value;
    }

    /**
     * 最近一次取数是否命中额度边界（402/429）；命中时不写缓存。
     */
    private transient boolean lastQuotaExhausted;

    /**
     * URL 编码关键词。
     *
     * @param keyword 关键词
     * @return 编码结果
     */
    private static String encode(String keyword) {
        return URLEncoder.encode(keyword, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
