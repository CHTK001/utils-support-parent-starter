package com.chua.common.support.config.parser;

import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.annotations.Spi;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 配置解析器 SPI 接口。
 * <p>
 * 该接口负责将原始配置数据（例如文件内容、环境变量或系统属性）
 * 解析并转换为标准化的键值对 {@link PropertySource}。
 * </p>
 * <p>
 * 每种配置格式都对应一个具体的 ConfigParser 实现类，按 SPI 名（大小写不敏感）取用：
 * <ul>
 *   <li>{@code properties}：Properties 文件解析器（沿用 JDK 的 ISO-8859-1 语义，
 *       非 ASCII 字符需写成 {@code \\uXXXX}）</li>
 *   <li>{@code xml}：XML 配置文件解析器</li>
 *   <li>{@code json} / {@code json5}：JSON、JSON5 配置文件解析器</li>
 *   <li>{@code jsonl}：JSON Lines 配置文件解析器</li>
 *   <li>{@code ini} / {@code cfg}：INI、CFG 配置文件解析器</li>
 *   <li>{@code yaml}、{@code toml}：由 filesystem-starter 模块提供</li>
 * </ul>
 * 系统环境变量与 JVM 系统属性不是「解析输入流」的场景，由
 * {@code com.chua.common.support.config.source.SystemEnvironmentPropertySource} /
 * {@code SystemPropertySource} 直接作为属性源提供，不注册为 ConfigParser。
 * </p>
 * <p>
 * 契约：
 * <ul>
 *   <li><b>输入流归调用方</b>：调用方负责打开与关闭；实现读取后<b>不得</b>关闭该流，
 *       以便同一个流按顺序解析多份配置。</li>
 *   <li><b>失败不抛异常</b>：解析失败统一记录日志并返回 {@link PropertySource#EMPTY}，
 *       避免一处配置写错把宿主启动打断。</li>
 *   <li><b>返回值绝不为 null</b>：空文件返回空的 {@link PropertySource}，非法内容返回
 *       {@link PropertySource#EMPTY}。</li>
 *   <li><b>键的形态</b>：扁平键（{@code server.port}）与嵌套 Map（{@code server} →
 *       {@code port}）都能被 {@link PropertySource#getProperty(String)} 的点号路径取到。</li>
 * </ul>
 * </p>
 *
 * @author CH
 * @since 2026/07/16
 */
@Spi
public interface ConfigParser {

    /**
     * 解析配置数据。
     * <p>
     * 该方法将原始配置数据转换为标准化的键值映射表。
     * </p>
     * <p>
     * 返回的属性源中，key 为配置键（通常是拼接后的全路径，例如 "server.port"），
     * value 为对应的配置值（可以是字符串或基本类型）。
     * </p>
     *
     * @param urlPath 原始配置数据的来源路径或标识符（如文件路径）
     * @param is      原始配置数据的输入流（归调用方所有，实现不得关闭）
     * @return 解析后的属性源，绝不为 null
     */
    PropertySource parse(String urlPath, InputStream is);

    /**
     * 读取输入流的全部文本（UTF-8，自动去除开头的 BOM），且不关闭输入流。
     * <p>
     * 供各实现统一使用：{@code parse} 不拥有输入流，读取后关闭会让调用方
     * 后续读取同一流时直接失败；同时避免各个实现各写一份「读文本 + 去 BOM」。
     * </p>
     *
     * @param is 输入流，允许为 null
     * @return 文本内容；输入流为 null 或读取失败时返回 null
     */
    static String readText(InputStream is) {
        if (is == null) {
            return null;
        }
        String text;
        try {
            text = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }
}
