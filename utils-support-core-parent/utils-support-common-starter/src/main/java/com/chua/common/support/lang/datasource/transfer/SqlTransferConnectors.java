package com.chua.common.support.lang.datasource.transfer;

import com.chua.common.support.spi.ServiceProvider;

import java.util.Locale;
import java.util.Set;

/**
 * 转换器门户：按目标语言取 {@link SqlTransferConnector}，并提供「SQL 文本进 / 目标语言出」
 * 与「目标语言进 / SQL 出」两个字符串入口。
 *
 * <p>实现通过 SPI 发现（{@code META-INF/extensions/...SqlTransferConnector}），
 * 查找大小写不敏感；{@link #languages()} 返回的是框架规范化后的大写扩展名。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SqlTransferConnectors {

    /**
     * 工具类，禁止实例化。
     */
    private SqlTransferConnectors() {
    }

    /**
     * 按目标语言取转换器。
     *
     * @param language 目标语言（大小写不敏感）
     * @return 转换器实例
     * @throws IllegalArgumentException 该语言未注册
     */
    public static SqlTransferConnector of(String language) {
        if (language == null || language.isBlank()) {
            throw new IllegalArgumentException("目标语言不能为空");
        }
        SqlTransferConnector connector = ServiceProvider.of(SqlTransferConnector.class).getExtension(language);
        if (connector == null) {
            throw new IllegalArgumentException("未注册的转换器: " + language
                    + "，已注册: " + languages());
        }
        return connector;
    }

    /**
     * 已注册的目标语言。
     *
     * @return 语言扩展名集合（大写）
     */
    public static Set<String> languages() {
        return ServiceProvider.of(SqlTransferConnector.class).getExtensions();
    }

    /**
     * 便捷入口：SQL 文本 → 目标语言。
     *
     * @param language 目标语言
     * @param sql      SQL 文本
     * @return 目标语言文本与参数
     */
    public static SqlTransferResult translate(String language, String sql) {
        return of(language).translateSql(sql);
    }

    /**
     * 便捷入口：目标语言 → SQL 文本。
     *
     * @param language        目标语言
     * @param nativeStatement 目标语言文本
     * @return SQL 文本
     */
    public static String toSql(String language, String nativeStatement) {
        return of(language).toSql(nativeStatement);
    }

    /**
     * 判断目标语言是否已注册。
     *
     * @param language 目标语言
     * @return 已注册返回 true
     */
    public static boolean supports(String language) {
        if (language == null || language.isBlank()) {
            return false;
        }
        return ServiceProvider.of(SqlTransferConnector.class)
                .getExtension(language.toUpperCase(Locale.ROOT)) != null;
    }
}
