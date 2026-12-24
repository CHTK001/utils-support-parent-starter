package com.chua.common.support.lang.datasource.ast;

import com.chua.common.support.spi.ServiceProvider;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * AST 解析门户：按语言取 {@link AstParser} SPI 实现。
 *
 * @author CH
 * @since 4.0.0.56
 */
public final class AstParsers {

    private AstParsers() {
    }

    /**
     * 按语言取解析器。
     *
     * @param language 语言标识（大小写不敏感）
     * @return 解析器
     */
    public static AstParser of(String language) {
        if (language == null || language.isBlank()) {
            throw new IllegalArgumentException("语言不能为空");
        }
        AstParser parser = ServiceProvider.of(AstParser.class).getExtension(language);
        if (parser == null) {
            throw new IllegalArgumentException("未注册的 AST 解析器: " + language + "，已注册: " + languages());
        }
        return parser;
    }

    /**
     * 已注册语言（大写）。
     *
     * @return 语言集合
     */
    public static Set<String> languages() {
        return ServiceProvider.of(AstParser.class).getExtensions();
    }

    /**
     * 解析语句。
     *
     * @param language   语言
     * @param statement  文本
     * @param parameters 参数
     * @return AST 语句
     */
    public static AstStatement parse(String language, String statement, List<Object> parameters) {
        return of(language).parse(statement, parameters);
    }

    /**
     * 是否已注册。
     *
     * @param language 语言
     * @return true 表示已注册
     */
    public static boolean supports(String language) {
        return language != null && !language.isBlank()
                && ServiceProvider.of(AstParser.class).getExtension(language.toUpperCase(Locale.ROOT)) != null;
    }
}
