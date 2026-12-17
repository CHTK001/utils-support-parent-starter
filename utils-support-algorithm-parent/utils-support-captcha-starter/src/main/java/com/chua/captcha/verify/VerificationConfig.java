package com.chua.captcha.verify;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录验证配置（图形验证码答案存储 + 动态口令参数 + 第三方服务商密钥）。
 *
 * <p>调用方按验证类型只填需要的部分：图形验证码需要 {@link #store()}；
 * 动态口令可用 {@code totpWindow}（默认 2，前后各允许 2 个时间窗）与
 * {@code totpStepSeconds}（默认 30）微调；第三方人机验证把服务商密钥放进
 * {@code values}，与 {@link CaptchaVerifyConfig} 同键。</p>
 *
 * @param values 键值对（第三方密钥、TOTP 参数）
 * @param store  图形验证码答案存储（可用 null，此时图形验证码一律返回「未配置」）
 * @author CH
 * @since 4.0.0
 */
public record VerificationConfig(Map<String, String> values, CaptchaCodeStore store) {

    /** 动态口令容差窗口数 */
    public static final String KEY_TOTP_WINDOW = "totpWindow";
    /** 动态口令时间步长（秒） */
    public static final String KEY_TOTP_STEP_SECONDS = "totpStepSeconds";

    public VerificationConfig {
        Map<String, String> clean = new LinkedHashMap<>();
        if (values != null) {
            values.forEach((key, value) -> {
                if (key != null && value != null) {
                    clean.put(key, value);
                }
            });
        }
        values = Map.copyOf(clean);
    }

    /**
     * 只用答案存储构造。
     *
     * @param store 图形验证码答案存储
     * @return 配置
     */
    public static VerificationConfig of(CaptchaCodeStore store) {
        return new VerificationConfig(null, store);
    }

    /**
     * 键值对 + 存储。
     *
     * @param values 键值对
     * @param store  存储
     * @return 配置
     */
    public static VerificationConfig of(Map<String, String> values, CaptchaCodeStore store) {
        return new VerificationConfig(values, store);
    }

    /**
     * 读配置值，缺失返回 null。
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
     * 读整数配置，缺失或非法回落默认值。
     *
     * @param key          键
     * @param defaultValue 默认值
     * @return 值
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
     * 转成第三方人机验证配置（同键透传）。
     *
     * @return 第三方配置
     */
    public CaptchaVerifyConfig thirdParty() {
        return CaptchaVerifyConfig.of(values);
    }
}
