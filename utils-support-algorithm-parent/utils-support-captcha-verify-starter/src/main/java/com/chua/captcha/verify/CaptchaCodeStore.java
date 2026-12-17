package com.chua.captcha.verify;

/**
 * 图形验证码答案存储（服务端签发的一个 key 对应一条答案）。
 *
 * <p>登录页的图形验证码需要「服务端出题、服务端校验」，答案不能回传给客户端；
 * 本接口就是答案的存放位置：签发时 {@code save(key, code, ttl)}，校验时 {@code get(key)}，
 * 通过后 {@code remove(key)}。实现按部署形态选择——单机用内存实现，
 * 多实例由宿主提供 Redis 等共享存储实现。</p>
 *
 * @author CH
 * @since 4.0.0
 */
public interface CaptchaCodeStore {

    /**
     * 保存一个验证码答案。
     *
     * @param key       验证码标识（客户端回传，服务端据此找答案）
     * @param code      验证码答案（大小写不敏感的文本）
     * @param ttlMillis 有效期（毫秒），≤0 表示不设过期
     */
    void save(String key, String code, long ttlMillis);

    /**
     * 读取答案，不存在或已过期返回 null。
     *
     * @param key 验证码标识
     * @return 答案
     */
    String get(String key);

    /**
     * 删除答案（校验通过后调用，避免同一答案被重复使用）。
     *
     * @param key 验证码标识
     */
    void remove(String key);
}
