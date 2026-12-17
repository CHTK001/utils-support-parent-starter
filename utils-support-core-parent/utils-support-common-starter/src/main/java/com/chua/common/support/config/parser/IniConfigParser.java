package com.chua.common.support.config.parser;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.config.source.MapPropertySource;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDescribe;
import lombok.extern.slf4j.Slf4j;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * INI / CFG 配置文件解析器。
 * <p>
 * 解析 Windows INI 风格的配置文件。节（section）即分组，按 {@code .} 逐级嵌套成 Map；
 * 键（含键名里的 {@code .}）同样按点号嵌套，因此：
 * <ul>
 *   <li>{@code getProperty("server")} 取到整个分组（Map）；</li>
 *   <li>{@code getProperty("server.port")} 与 {@code getInteger("server.port")} 直接取到组内取值；</li>
 *   <li>{@link PropertySource#toMap()} 得到与 YAML/JSON 同形的嵌套结构，可自行 flatten。</li>
 * </ul>
 * </p>
 *
 * <h3>1. 分组与键</h3>
 * <pre>{@code
 * app.name = demo          ; 无节 → 全局键
 *
 * [server]                 ; 节即分组
 * port = 8080              → getProperty("server") = {port=8080}
 *                          → getInteger("server.port") = 8080
 *
 * [server.pool]            ; 多级节按点号嵌套
 * size = 10                → server.pool.size=10
 *
 * [user.1]                 ; 编号节天然形成一批同构分组
 * name = a                 → user.1.name=a
 * }</pre>
 * 键值分隔符支持 {@code =} 与 {@code :}（取行内第一个），值两端空白会被去掉。
 *
 * <h3>2. 注释</h3>
 * 整行注释以 {@code ;} 或 {@code #} 开头（允许前置空白）；
 * 行内注释只在 {@code ;}/{@code #} <b>前面是空白</b>时生效，
 * 因此 {@code url = http://a/b#c} 不会被截断，而 {@code size = 10 ; 单位} 会。
 *
 * <h3>3. 引号与转义</h3>
 * 值（以及键、节名）可用成对的 {@code "} 或 {@code '} 包裹，包裹内的注释符与空白原样保留；
 * 包裹内的 {@code \n}、{@code \r}、{@code \t}、{@code \b}、{@code \f}、{@code \\}、{@code \"}、
 * {@code \'} 以及「反斜杠 + 四位十六进制」形式的字符编码都会被解码，其它反斜杠组合原样保留；
 * 引号未成对时按普通文本处理，不报错。
 *
 * <h3>4. 续行</h3>
 * 行尾单个 {@code \} 表示续接下一行（续行去掉自身首尾空白后拼接），
 * {@code \\} 结尾不触发续行。
 *
 * <h3>5. 边界约定</h3>
 * <ul>
 *   <li>值一律保持字符串原样，不推断 {@code 0x10}/{@code true}/前导零等类型；
 *       需要数字或布尔值时由 {@link PropertySource#getInteger(String)} 等消费端转换。</li>
 *   <li>同一键重复出现时以<b>最后一次</b>为准（与 properties 的 {@code load} 语义一致）。</li>
 *   <li>同一名字既是标量又要当分组时以分组为准（{@code a = 1} 后再出现 {@code [a]}，
 *       {@code a} 变成 Map，{@code a.b=2} 可读，原标量不再保留）。</li>
 *   <li>除节标题外，没有分隔符的行视为非法行：跳过并记 debug 日志，不臆造空值。</li>
 *   <li>非法的节标题（缺少 {@code ]} 或节名为空）只记 debug 日志并<b>保持</b>当前分组，
 *       避免后续键被静默挪到错误的分组下。</li>
 *   <li>空文件是合法输入，返回空属性源而不是 {@link PropertySource#EMPTY}。</li>
 *   <li>输入流归调用方所有，本实现读取后不关闭（见 {@link ConfigParser#parse}）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi({"ini", "cfg"})
@SpiDescribe("INI/CFG 配置文件解析器")
public class IniConfigParser implements ConfigParser {

    /**
     * 键值分隔符：等号
     */
    private static final char EQUALS = '=';

    /**
     * 键值分隔符：冒号
     */
    private static final char COLON = ':';

    /**
     * 行注释起始字符
     */
    private static final String COMMENT_PREFIXES = ";#";

    /**
     * 续行符 / 转义符
     */
    private static final char CONTINUATION = '\\';

    /**
     * 节标题左界
     */
    private static final char SECTION_OPEN = '[';

    /**
     * 节标题右界
     */
    private static final char SECTION_CLOSE = ']';

    /**
     * 分组与键的路径分隔符
     */
    private static final char PATH_SEPARATOR = '.';

    /**
     * 换行符模式：兼容 {@code \r\n}、{@code \n} 与 {@code \r}
     */
    private static final String LINE_SEPARATOR = "\\R";

    /**
     * 解析 INI / CFG 配置。
     *
     * @param urlPath 配置来源路径或标识符，用于属性源命名与日志
     * @param is      配置输入流，归调用方所有
     * @return 嵌套结构（节=分组）的属性源；读取失败返回 {@link PropertySource#EMPTY}
     */
    @Override
    public PropertySource parse(String urlPath, InputStream is) {
        String content = ConfigParser.readText(is);
        if (content == null) {
            log.error("读取 INI 配置文件失败: {}", urlPath);
            return PropertySource.EMPTY;
        }

        Map<String, Object> result = Wraps.linkedMap();
        List<String> group = Wraps.list();
        String[] lines = content.split(LINE_SEPARATOR, -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            // 续行：行尾单个反斜杠拼接下一行（下一行去掉首尾空白）
            while (endsWithContinuation(line) && i + 1 < lines.length) {
                line = line.substring(0, line.length() - 1) + lines[++i].trim();
            }
            line = line.trim();
            if (line.isEmpty() || isCommentLine(line)) {
                continue;
            }
            if (line.charAt(0) == SECTION_OPEN) {
                List<String> parsed = parseSection(line, urlPath);
                if (parsed != null) {
                    group = parsed;
                }
                continue;
            }

            int separator = indexOfSeparator(line);
            if (separator <= 0) {
                log.debug("跳过无键值分隔符的 INI 行: {} -> {}", urlPath, line);
                continue;
            }
            String key = unquote(line.substring(0, separator).trim());
            if (key.isEmpty()) {
                log.debug("跳过空键的 INI 行: {} -> {}", urlPath, line);
                continue;
            }
            String value = unquote(stripInlineComment(line.substring(separator + 1)));
            putProperty(result, group, key, value);
        }
        return new MapPropertySource(urlPath, result);
    }

    /**
     * 按「当前分组 + 键路径」写入取值，逐级嵌套；中途遇到标量时用新分组替换。
     *
     * @param root  结果根 Map
     * @param group 当前节展开后的分组路径
     * @param key   键名（含 {@code .} 时按层级拆开）
     * @param value 取值（字符串原样）
     */
    private static void putProperty(Map<String, Object> root, List<String> group, String key, String value) {
        List<String> keyPath = splitPath(key);
        if (keyPath.isEmpty()) {
            return;
        }
        Map<String, Object> current = descend(root, group);
        int last = keyPath.size() - 1;
        for (int i = 0; i < last; i++) {
            current = descendOne(current, keyPath.get(i));
        }
        current.put(keyPath.get(last), value);
    }

    /**
     * 沿路径逐级下降，缺失的层级自动创建分组。
     *
     * @param root 起点 Map
     * @param path 路径片段
     * @return 末级 Map
     */
    private static Map<String, Object> descend(Map<String, Object> root, List<String> path) {
        Map<String, Object> current = root;
        for (String segment : path) {
            current = descendOne(current, segment);
        }
        return current;
    }

    /**
     * 下降一级；同名标量会被替换为分组（同名时以分组为准）。
     *
     * @param parent  父 Map
     * @param segment 片段
     * @return 该片段对应的分组 Map
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> descendOne(Map<String, Object> parent, String segment) {
        Object existing = parent.get(segment);
        if (existing instanceof Map<?, ?> nested) {
            return (Map<String, Object>) nested;
        }
        Map<String, Object> child = Wraps.linkedMap();
        parent.put(segment, child);
        return child;
    }

    /**
     * 解析节标题为分组路径。
     *
     * @param line    已 trim 的整行文本，首字符为 {@code [}
     * @param urlPath 配置来源，仅用于日志
     * @return 分组路径；标题非法时返回 null（表示保持当前分组）
     */
    private static List<String> parseSection(String line, String urlPath) {
        int close = line.indexOf(SECTION_CLOSE);
        if (close < 0) {
            log.debug("跳过缺少 ']' 的 INI 节标题: {} -> {}", urlPath, line);
            return null;
        }
        String name = unquote(line.substring(1, close).trim());
        if (name.isEmpty()) {
            log.debug("跳过空节名的 INI 节标题: {} -> {}", urlPath, line);
            return null;
        }
        return splitPath(name);
    }

    /**
     * 按分组路径拆分段（点号分隔，空片段忽略）。
     *
     * @param text 节名或键名
     * @return 路径片段列表
     */
    private static List<String> splitPath(String text) {
        List<String> segments = Wraps.list(4);
        for (String segment : text.split("\\.", -1)) {
            String trimmed = segment.trim();
            if (!trimmed.isEmpty()) {
                segments.add(trimmed);
            }
        }
        return segments;
    }

    /**
     * 判断是否整行注释。
     *
     * @param line 已 trim 的整行文本
     * @return 首字符为注释符时返回 true
     */
    private static boolean isCommentLine(String line) {
        return COMMENT_PREFIXES.indexOf(line.charAt(0)) >= 0;
    }

    /**
     * 判断行尾是否为续行符（不被 {@code \\} 转义的单个反斜杠）。
     *
     * @param line 整行文本
     * @return 需要续接下一行时返回 true
     */
    private static boolean endsWithContinuation(String line) {
        int count = 0;
        for (int i = line.length() - 1; i >= 0 && line.charAt(i) == CONTINUATION; i--) {
            count++;
        }
        return (count & 1) == 1;
    }

    /**
     * 定位键值分隔符（{@code =} 或 {@code :}）在引号之外第一次出现的位置。
     *
     * @param line 整行文本
     * @return 分隔符下标；不存在时返回 -1
     */
    private static int indexOfSeparator(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (isQuote(c)) {
                i = skipQuoted(line, i);
                continue;
            }
            if (c == EQUALS || c == COLON) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 跳过一个引号区间，返回结束引号的下标。
     *
     * @param text  文本
     * @param start 起始引号下标
     * @return 配对结束引号的下标；未闭合时返回文本末尾下标
     */
    private static int skipQuoted(String text, int start) {
        char quote = text.charAt(start);
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == CONTINUATION) {
                i++;
                continue;
            }
            if (c == quote) {
                return i;
            }
        }
        return text.length() - 1;
    }

    /**
     * 去掉行内注释并 trim 两端空白（引号内的注释符不生效）。
     *
     * @param rawValue 分隔符之后的原始文本
     * @return 去注释后的值文本
     */
    private static String stripInlineComment(String rawValue) {
        for (int i = 0; i < rawValue.length(); i++) {
            char c = rawValue.charAt(i);
            if (isQuote(c)) {
                i = skipQuoted(rawValue, i);
                continue;
            }
            boolean commentStart = COMMENT_PREFIXES.indexOf(c) >= 0
                    && (i == 0 || Character.isWhitespace(rawValue.charAt(i - 1)));
            if (commentStart) {
                return rawValue.substring(0, i).trim();
            }
        }
        return rawValue.trim();
    }

    /**
     * 去掉成对包裹的引号并解码转义；未成对引号原样返回。
     *
     * @param text 文本
     * @return 去引号后的文本
     */
    private static String unquote(String text) {
        if (text.length() < 2) {
            return text;
        }
        char quote = text.charAt(0);
        if (!isQuote(quote) || skipQuoted(text, 0) != text.length() - 1) {
            return text;
        }
        return unescape(text.substring(1, text.length() - 1));
    }

    /**
     * 解码引号包裹值中的转义序列；未知转义原样保留。
     *
     * @param text 引号内部文本
     * @return 解码后的文本
     */
    private static String unescape(String text) {
        if (text.indexOf(CONTINUATION) < 0) {
            return text;
        }
        StringBuilder builder = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != CONTINUATION || i + 1 >= text.length()) {
                builder.append(c);
                continue;
            }
            char escaped = text.charAt(++i);
            switch (escaped) {
                case 'n':
                    builder.append('\n');
                    break;
                case 'r':
                    builder.append('\r');
                    break;
                case 't':
                    builder.append('\t');
                    break;
                case 'b':
                    builder.append('\b');
                    break;
                case 'f':
                    builder.append('\f');
                    break;
                case 'u':
                    i = appendUnicode(builder, text, i);
                    break;
                case '\\':
                case '"':
                case '\'':
                    builder.append(escaped);
                    break;
                default:
                    builder.append(CONTINUATION).append(escaped);
                    break;
            }
        }
        return builder.toString();
    }

    /**
     * 解码 {@code \} 加四位十六进制字符。
     *
     * @param builder 输出缓冲
     * @param text    引号内部文本
     * @param index   {@code u} 所在下标
     * @return 已消费的最后一个字符下标
     */
    private static int appendUnicode(StringBuilder builder, String text, int index) {
        int end = index + 5;
        if (end > text.length()) {
            builder.append(CONTINUATION).append('u');
            return index;
        }
        String hex = text.substring(index + 1, end);
        try {
            builder.append((char) Integer.parseInt(hex, 16));
        } catch (NumberFormatException e) {
            builder.append(CONTINUATION).append('u').append(hex);
        }
        return end - 1;
    }

    /**
     * 判断是否为引号字符。
     *
     * @param c 字符
     * @return 单引号或双引号返回 true
     */
    private static boolean isQuote(char c) {
        return c == '"' || c == '\'';
    }
}
