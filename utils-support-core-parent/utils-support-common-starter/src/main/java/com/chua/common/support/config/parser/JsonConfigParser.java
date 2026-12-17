package com.chua.common.support.config.parser;

import com.chua.common.support.condition.Precondition;
import com.chua.common.support.config.source.MapPropertySource;
import com.chua.common.support.config.source.PropertiesMutiPropertySource;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.util.List;
import java.util.Map;


/**
 * JSON/JSON5 config parser
 * <p>
 * Supports JSON5 features:
 * <ul>
 *     <li>Single-line and multi-line comments</li>
 *     <li>Trailing commas</li>
 *     <li>Single quoted strings</li>
 *     <li>Hexadecimal numbers</li>
 *     <li>Unquoted object keys</li>
 * </ul>
 *
 * @author CH
 * @since 2023-09-05
 */
@Slf4j
@Spi({"json", "json5"})
public class JsonConfigParser implements ConfigParser {

    /**
     * 解析
     */
    @Override
    public PropertySource parse(String urlPath, InputStream is) {
        return Precondition.<PropertySource>tryGet(() -> {
            // 读取后不关闭调用方的流（见 ConfigParser#parse 契约）
            String content = ConfigParser.readText(is);
            if (content == null) {
                throw new IllegalStateException("读取配置流失败: " + urlPath);
            }
            String trimmed = content.trim();

            // Check if List or Object
            return Precondition.ifTrue(trimmed.startsWith("["))
                    // List format, use MutiPropertySource
                    .<PropertySource>ifTrueGet(() -> new PropertiesMutiPropertySource(urlPath,
                            Json.fromJson(trimmed, List.class)))
                    // Object format
                    .orElse(() -> new MapPropertySource(urlPath, Json.fromJson(trimmed, Map.class)));
        }).orElseGet(e -> {
            log.error("Failed to parse JSON/JSON5 config file: {}", e.getMessage(), e);
            return PropertySource.EMPTY;
        });
    }
}
