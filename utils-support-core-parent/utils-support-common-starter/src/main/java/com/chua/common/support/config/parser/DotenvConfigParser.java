package com.chua.common.support.config.parser;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.config.source.MapPropertySource;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDescribe;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.util.Map;

/**
 * dotenv（{@code .env}）配置文件解析器。
 * <p>
 * 解析「一行一个键值」的环境变量文件，输出扁平键值（键名原样保留，不做点号分组），
 * 只有值会被去引号与解转义：
 * <ul>
 *   <li>{@code KEY=value}、{@code KEY=}（空值）、{@code export KEY=value}（前缀被忽略）；</li>
 *   <li>单引号 {@code 'x'} = 字面量（不解转义），双引号 {@code "x"} = 解 {@code \n \t \" \\} 等转义；</li>
 *   <li>{@code #} 整行注释；行内注释只在 {@code #} 前面是空白时生效（{@code URL=http://a#b} 不被截断）；</li>
 *   <li>重复键以最后一次为准；空文件返回空属性源。</li>
 * </ul>
 * 与 sysenv 不同，本解析器只读文件内容，不合并进程环境变量；需要合并时由调用方按优先级叠加属性源。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi({"dotenv", "env"})
@SpiDescribe("dotenv (.env) 配置文件解析器")
public class DotenvConfigParser implements ConfigParser {

    /**
     * 环境变量赋值前缀
     */
    private static final String EXPORT = "export";

    /**
     * 注释起始字符
     */
    private static final String COMMENT_PREFIXES = "#";

    /**
     * 键值分隔符
     */
    private static final char SEPARATOR = '=';

    /**
     * 换行符模式：兼容 {@code \r\n}、{@code \n} 与 {@code \r}
     */
    private static final String LINE_SEPARATOR = "\\R";

    /**
     * 解析 dotenv 配置。
     *
     * @param urlPath 配置来源路径或标识符，用于属性源命名与日志
     * @param is      配置输入流，归调用方所有
     * @return 扁平键值属性源；读取失败返回 {@link PropertySource#EMPTY}
     */
    @Override
    public PropertySource parse(String urlPath, InputStream is) {
        String content = ConfigParser.readText(is);
        if (content == null) {
            log.error("读取 dotenv 配置失败: {}", urlPath);
            return PropertySource.EMPTY;
        }

        Map<String, Object> result = Wraps.linkedMap();
        for (String rawLine : content.split(LINE_SEPARATOR, -1)) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.charAt(0) == COMMENT_PREFIXES.charAt(0)) {
                continue;
            }
            line = removeExportPrefix(line);
            int separator = ConfigLineUtils.indexOfSeparator(line, SEPARATOR);
            if (separator <= 0) {
                log.debug("跳过无赋值符的 dotenv 行: {} -> {}", urlPath, line);
                continue;
            }
            String key = ConfigLineUtils.unquote(line.substring(0, separator).trim());
            if (key.isEmpty()) {
                log.debug("跳过空键的 dotenv 行: {} -> {}", urlPath, line);
                continue;
            }
            String quoted = ConfigLineUtils.stripInlineComment(line.substring(separator + 1), COMMENT_PREFIXES);
            // 单引号是字面量（不解转义），双引号与裸值才解转义
            boolean literal = !quoted.isEmpty() && quoted.charAt(0) == '\'';
            result.put(key, ConfigLineUtils.unquote(quoted, !literal));
        }
        return new MapPropertySource(urlPath, result);
    }

    /**
     * 去掉行首的 {@code export} 前缀（仅当前缀独立成词）。
     *
     * @param line 已 trim 的整行文本
     * @return 去掉前缀后的文本
     */
    private static String removeExportPrefix(String line) {
        if (line.length() <= EXPORT.length() || !line.startsWith(EXPORT)) {
            return line;
        }
        char next = line.charAt(EXPORT.length());
        return Character.isWhitespace(next) ? line.substring(EXPORT.length()).trim() : line;
    }
}
