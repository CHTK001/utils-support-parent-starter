package com.chua.filesystem.support.config.parser.impl;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.config.parser.ConfigParser;
import com.chua.common.support.config.source.MapPropertySource;
import com.chua.common.support.config.source.PropertiesMutiPropertySource;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDescribe;
import lombok.extern.slf4j.Slf4j;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * YAML 配置文件解析器。
 *
 * <p>解析 YAML 格式的配置文件（.yaml 或 .yml 后缀，两个扩展名都登记为 SPI 别名——
 * 调用方常拿文件扩展名直接当 SPI 名）。</p>
 *
 * <p>解析规则：
 * <ul>
 *   <li>保留嵌套结构：{@code server.port} 这类点号路径由 {@link PropertySource} 逐级穿透；</li>
 *   <li>多文档（{@code ---} 分隔）逐份合并，后面的文档覆盖前面的同名键；</li>
 *   <li>文档根是列表时（如清单文件）交给 {@link PropertiesMutiPropertySource}，与 JSON 根列表同口径；</li>
 *   <li>基础类型（字符串、数字、布尔值）直接作为 value；</li>
 *   <li>使用 {@link SafeConstructor}，不接受 {@code !!类名} 标签——配置不该被当成对象反序列化。</li>
 * </ul></p>
 *
 * <p>示例：</p>
 * <pre>
 *   server:
 *     port: 8080
 *     host: localhost
 *   app:
 *     name: my-app
 *     profiles:
 *       - dev
 *       - test
 *   // 读取结果：
 *   // getInteger("server.port") = 8080
 *   // getString("app.name") = "my-app"
 *   // getList("app.profiles") = ["dev", "test"]
 * </pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Slf4j
@Spi({"yaml", "yml"})
@SpiDescribe("YAML 配置文件解析器")
public class YamlConfigParser implements ConfigParser {

    /**
     * 解析 YAML 配置。
     *
     * @param urlPath 配置来源路径或标识符，用于属性源命名与日志
     * @param is      配置输入流，归调用方所有
     * @return 属性源；读取失败或全部文档都被忽略时返回空属性源
     */
    @Override
    public PropertySource parse(String urlPath, InputStream is) {
        if (is == null) {
            log.error("[filesystem-parser] 读取 YAML 配置失败: {} 输入流为空", urlPath);
            return PropertySource.EMPTY;
        }
        Map<String, Object> merged = Wraps.linkedMap();
        List<Object> items = Wraps.list();
        try {
            Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
            for (Object document : yaml.loadAll(is)) {
                if (document == null) {
                    continue;
                }
                if (document instanceof Map<?, ?> map) {
                    merge(merged, map);
                    continue;
                }
                if (document instanceof List<?> list) {
                    items.addAll(list);
                    continue;
                }
                log.warn("[filesystem-parser] YAML 文档根既不是 Map 也不是 List，已忽略: {}", urlPath);
            }
        } catch (Exception e) {
            log.warn("[filesystem-parser] 解析 YAML 配置失败: {}", urlPath, e);
        }

        if (merged.isEmpty() && !items.isEmpty()) {
            return new PropertiesMutiPropertySource(urlPath, items);
        }
        log.debug("[filesystem-parser] 解析 YAML 配置成功，共 {} 项", merged.size());
        return new MapPropertySource(urlPath, merged);
    }

    /**
     * 深度合并一份文档到结果：同名分组递归合并，同名叶子键后者覆盖。
     *
     * @param target 结果 Map
     * @param source 单个文档的 Map
     */
    @SuppressWarnings("unchecked")
    private static void merge(Map<String, Object> target, Map<?, ?> source) {
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            Object existing = target.get(key);
            if (existing instanceof Map<?, ?> existingGroup && value instanceof Map<?, ?> valueGroup) {
                // 只覆盖同名叶子键，不能整块替换前一份文档的 server 分组
                merge((Map<String, Object>) existingGroup, valueGroup);
                continue;
            }
            target.put(key, value);
        }
    }
}
