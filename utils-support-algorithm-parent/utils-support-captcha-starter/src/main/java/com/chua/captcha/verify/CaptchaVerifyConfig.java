package com.chua.captcha.verify;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 第三方验证码校验配置（各服务商的密钥与地址）。
 *
 * <p>配置以键值对承载，各实现只读自己需要的键，未配置的键保持缺省行为。
 * 约定键名：</p>
 * <table border="1">
 *   <caption>服务商配置键</caption>
 *   <tr><th>provider</th><th>必需键</th><th>可选键</th></tr>
 *   <tr><td>aliyun</td><td>accessKeyId、accessKeySecret</td><td>sceneId、endpoint、connectTimeout、readTimeout、proxyHost、proxyPort</td></tr>
 *   <tr><td>geetest</td><td>captchaKey（私钥）</td><td>endpoint、connectTimeout、readTimeout、proxyHost、proxyPort</td></tr>
 *   <tr><td>tencent</td><td>secretId、secretKey、captchaAppId、appSecretKey</td><td>endpoint、region、connectTimeout、readTimeout、proxyHost、proxyPort</td></tr>
 *   <tr><td>turnstile</td><td>secretKey</td><td>endpoint、connectTimeout、readTimeout、proxyHost、proxyPort</td></tr>
 * </table>
 *
 * <p>{@code endpoint} 用于私有化部署、代理转发与自动化测试替换服务商地址，
 * 不写时使用服务商官方地址。</p>
 *
 * @param values 配置键值对
 * @author CH
 * @since 4.0.0
 */
public record CaptchaVerifyConfig(Map<String, String> values) {

    /** 连接超时（毫秒），默认 5000 */
    public static final String KEY_CONNECT_TIMEOUT = "connectTimeout";
    /** 读超时（毫秒），默认 8000 */
    public static final String KEY_READ_TIMEOUT = "readTimeout";
    /** 代理主机 */
    public static final String KEY_PROXY_HOST = "proxyHost";
    /** 代理端口 */
    public static final String KEY_PROXY_PORT = "proxyPort";
    /** 服务商地址覆盖 */
    public static final String KEY_ENDPOINT = "endpoint";

    public CaptchaVerifyConfig {
        if (values == null || values.isEmpty()) {
            values = Map.of();
        } else {
            Map<String, String> clean = new LinkedHashMap<>();
            values.forEach((key, value) -> {
                if (key != null && value != null) {
                    clean.put(key, value);
                }
            });
            values = Map.copyOf(clean);
        }
    }

    /**
     * 由键值对构造配置。
     *
     * @param values 键值对，可为 null
     * @return 配置
     */
    public static CaptchaVerifyConfig of(Map<String, String> values) {
        return new CaptchaVerifyConfig(values);
    }

    /**
     * 空配置（所有键缺省）。
     *
     * @return 空配置
     */
    public static CaptchaVerifyConfig empty() {
        return new CaptchaVerifyConfig(null);
    }

    /**
     * 读配置值（去首尾空白），键不存在或为空串返回 null。
     *
     * @param key 键
     * @return 值
     */
    public String get(String key) {
        String value = values.get(key);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 读配置值，缺省回落给定值。
     *
     * @param key          键
     * @param defaultValue 缺省值
     * @return 值
     */
    public String getOrDefault(String key, String defaultValue) {
        String value = get(key);
        return value == null ? defaultValue : value;
    }

    /**
     * 读配置值，缺失时抛参数异常（由门户统一转成失败结果）。
     *
     * @param key 键
     * @return 值
     */
    public String require(String key) {
        String value = get(key);
        if (value == null) {
            throw new IllegalArgumentException("第三方验证码缺少配置项: " + key);
        }
        return value;
    }

    /**
     * 读整数配置，非法值回落缺省。
     *
     * @param key          键
     * @param defaultValue 缺省值
     * @return 整数配置
     */
    public int getInt(String key, int defaultValue) {
        String value = get(key);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * 是否配置了该键。
     *
     * @param key 键
     * @return 存在且非空返回 true
     */
    public boolean has(String key) {
        return get(key) != null;
    }

    /**
     * 追加/覆盖一个配置项，用于业务侧在基础配置上补动态值。
     *
     * @param key   键
     * @param value 值
     * @return 新配置（不可变）
     */
    public CaptchaVerifyConfig with(String key, String value) {
        Map<String, String> copy = new LinkedHashMap<>(values);
        copy.put(key, value);
        return new CaptchaVerifyConfig(copy);
    }

    /**
     * 代理主机，未配置返回 null。
     *
     * @return 代理主机
     */
    public String proxyHost() {
        return get(KEY_PROXY_HOST);
    }

    /**
     * 代理端口，未配置或非法返回 0。
     *
     * @return 代理端口
     */
    public int proxyPort() {
        return getInt(KEY_PROXY_PORT, 0);
    }

    /**
     * 连接超时（毫秒）。
     *
     * @return 连接超时
     */
    public int connectTimeout() {
        return getInt(KEY_CONNECT_TIMEOUT, 5000);
    }

    /**
     * 读超时（毫秒）。
     *
     * @return 读超时
     */
    public int readTimeout() {
        return getInt(KEY_READ_TIMEOUT, 8000);
    }
}
