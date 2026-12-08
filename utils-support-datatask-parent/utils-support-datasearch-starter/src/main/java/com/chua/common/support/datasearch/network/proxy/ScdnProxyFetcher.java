package com.chua.common.support.datasearch.network.proxy;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;

/**
 * 从 scdn.io 获取免费代理。
 *
 * <p>调用 {@code /api/get_proxy.php} 接口，按协议与数量拉取代理列表，
 * 响应形如 {@code {"code":200,"data":{"proxies":["ip:port",...]}}}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("scdn")
public class ScdnProxyFetcher implements ProxyFetcher {

    /**
     * scdn 代理接口地址（默认 http 协议、20 条、中国大陆）。
     */
    private static final String URL =
            "https://proxy.scdn.io/api/get_proxy.php?protocol=http&count=20&country_code=CN";

    /**
     * 获取代理
     */
    @Override
    public List<String> fetchProxies() {
        List<String> proxies = Wraps.list();
        try {
            String json = HttpClientFactory.of(URL).get().getBodyString();
            Map<String, Object> map = Json.fromJson(json, Map.class);
            if (map == null) {
                return proxies;
            }
            Object data = map.get("data");
            if (data instanceof Map<?, ?> dataMap) {
                Object listObj = dataMap.get("proxies");
                if (listObj instanceof List<?> list) {
                    for (Object item : list) {
                        if (item != null && !String.valueOf(item).isBlank()) {
                            proxies.add(String.valueOf(item));
                        }
                    }
                }
            }
        } catch (Exception e) {
            log.debug("[datasearch] 抓取 SCDN 免费代理失败，返回已收集结果: {}", e.getMessage());
        }
        return proxies;
    }

    @Override
    public String getSourceName() {
        return "scdn";
    }
}
