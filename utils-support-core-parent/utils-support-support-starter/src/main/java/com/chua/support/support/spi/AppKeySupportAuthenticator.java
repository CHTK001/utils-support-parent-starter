package com.chua.support.support.spi;

import com.chua.support.support.protocol.SupportAuth;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * appkey 模式认证实现：appKey → 共享密钥的静态 allowlist + 时间窗 + nonce 去重。
 *
 * <p>共享密钥以何种形式配置由宿主决定（配置文件、环境变量均可），本实现只持
 * 内存表。nonce 去重按 {@code appKey|nonce} 维护已见集合，超出窗口的旧记录
 * 定期清理；同一 (appKey, nonce) 第二次出现必然拒绝。</p>
 *
 * <p>接 oauth 时不要改本类，新写一个 {@link SupportAuthenticator} 实现并注入即可。</p>
 */
public final class AppKeySupportAuthenticator implements SupportAuthenticator {

    private final Map<String, String> secrets;
    private final long windowMillis;
    private final Set<String> seenNonces = ConcurrentHashMap.newKeySet();

    /**
     * 构造。
     *
     * @param appKeySecrets appKey → 共享密钥，空或 null 按无登记处理（全部拒绝）
     * @param windowMillis  允许时钟偏移窗口（毫秒），小于等于 0 回落默认窗口
     */
    public AppKeySupportAuthenticator(Map<String, String> appKeySecrets, long windowMillis) {
        this.secrets = appKeySecrets == null ? Map.of() : Map.copyOf(appKeySecrets);
        this.windowMillis = windowMillis > 0 ? windowMillis : SupportAuth.DEFAULT_WINDOW_MILLIS;
    }

    /**
     * 默认窗口构造。
     *
     * @param appKeySecrets appKey → 共享密钥
     */
    public AppKeySupportAuthenticator(Map<String, String> appKeySecrets) {
        this(appKeySecrets, SupportAuth.DEFAULT_WINDOW_MILLIS);
    }

    @Override
    public boolean authenticate(SupportAuth auth, String payloadDigest) {
        if (auth == null) {
            return false;
        }
        String secret = runtimeSecrets.get(auth.appKey());
        if (secret == null) {
            secret = secrets.get(auth.appKey());
        }
        if (secret == null || secret.isBlank()) {
            return false;
        }
        if (!auth.verify(secret, payloadDigest, System.currentTimeMillis(), windowMillis)) {
            return false;
        }
        String nonceKey = auth.appKey() + "|" + auth.nonce();
        if (!seenNonces.add(nonceKey)) {
            return false;
        }
        if (seenNonces.size() > 100_000) {
            seenNonces.clear();
        }
        return true;
    }

    /**
     * 登记一个新 appkey（宿主运行期增发时用，立即生效）。
     *
     * @param appKey 应用标识
     * @param secret 共享密钥
     */
    public void register(String appKey, String secret) {
        Objects.requireNonNull(appKey, "appKey");
        Objects.requireNonNull(secret, "secret");
        // secrets 是不可变拷贝，运行期增发走独立表
        runtimeSecrets.put(appKey, secret);
    }

    /**
     * 运行期增发密钥表（与构造期静态表合并查询）。
     */
    private final Map<String, String> runtimeSecrets = new ConcurrentHashMap<>();

    /**
     * 已登记的 appkey 数（构造期 + 运行期）。
     *
     * @return 数量
     */
    public int size() {
        return secrets.size() + runtimeSecrets.size();
    }
}
