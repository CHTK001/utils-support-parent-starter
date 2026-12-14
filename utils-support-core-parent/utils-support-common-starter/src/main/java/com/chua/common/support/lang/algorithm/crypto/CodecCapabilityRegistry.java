// A20/A30/A31: 注册表行含类型名/提供者名/前缀等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.crypto;

import com.chua.common.support.lang.algorithm.crypto.CodecCapability.Direction;
import com.chua.common.support.lang.algorithm.crypto.CodecCapability.Recommendation;
import com.chua.common.support.spi.ServiceProvider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Codec / StreamCodec 能力清单门户。
 *
 * <p>两层来源：</p>
 * <ul>
 *   <li>内置目录：本模块自带实现的静态能力行（方向、密钥形状、前缀、随机 IV、兼容口径），
 *       这是宿主排障与页面表单提示的权威口径；</li>
 *   <li>SPI 动态发现：{@code ServiceProvider.of(Codec.class).getExtensions()} 的实时注册名
 *       与内置目录取并集——外部扩展算法（如经 OSGi 动态发布）能被列出，但只有名字、
 *       无能力行（{@link CodecCapability#direction()} 等为默认中性值），并明确标注为外部项。</li>
 * </ul>
 *
 * <p>本类只回答「有哪些算法、什么形状」；「当前能不能用」必须走
 * {@link CodecPrecheck#check(String, String)} 实跑。能力行永不冒充可用性结论。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class CodecCapabilityRegistry {

    /**
     * 内置能力目录（规范名 → 能力行），顺序即页面默认展示顺序。
     */
    private static final Map<String, CodecCapability> BUILT_IN = new LinkedHashMap<>();

    static {
        register(new CodecCapability("hex", List.of(), false, Direction.ENCODING_ONLY,
                "无需密钥（key 忽略）", "", false, false, false, false, null,
                Recommendation.NEUTRAL, "纯十六进制编码，不是加密；仅兼容未配置密钥时的旧传输口径"));
        register(new CodecCapability("aes", List.of("aes-cbc"), false, Direction.BIDIRECTIONAL,
                "口令原文（任意长度，SHA-256 派生密钥与 IV）", "", false, false, false, false, null,
                Recommendation.LEGACY_ONLY, "AES-256-CBC 确定性派生 IV，与前端请求体线协议对齐；只提供机密性不提供完整性，新增业务用 aes-gcm"));
        register(new CodecCapability("aes-gcm", List.of(), true, Direction.BIDIRECTIONAL,
                "口令原文（任意长度，SHA-256 派生 32B 密钥；流式版 idem）", "g1:", true, true, true, false, null,
                Recommendation.RECOMMENDED, "AES-256-GCM 随机 IV + 认证标签；无前缀旧 CBC 帧只读兼容，新写入一律 GCM"));
        register(new CodecCapability("des", List.of(), false, Direction.BIDIRECTIONAL,
                "口令原文（SHA-256 取前 8B 作 DES 密钥）", "", false, false, false, false, null,
                Recommendation.LEGACY_ONLY, "DES 密钥空间过小，仅兼容老配置，新增业务用 aes-gcm 或 sm4"));
        register(new CodecCapability("sm4", List.of("sm4-ecb"), false, Direction.BIDIRECTIONAL,
                "口令原文（SHA-256 取前 16B 作 SM4 密钥，ECB）", "", false, false, false, false, "bc",
                Recommendation.NEUTRAL, "国密 SM4/ECB；实现依赖 utils-support-jdk15on-starter 的 bc 提供者，缺失时预检明确失败"));
        register(new CodecCapability("keylog", List.of("hpke"), true, Direction.ASYMMETRIC_SPLIT,
                "client:<公钥hex>[#指纹] / server:<私钥hex> / pair:<公钥hex>:<私钥hex>", "k2:", true, true, false, true, null,
                Recommendation.RECOMMENDED, "X25519 临时 ECDH + HKDF + AES-256-GCM；消息级单帧各自协商，流式握手一次；hpke 为同实现别名"));
    }

    private CodecCapabilityRegistry() {
    }

    /**
     * 全部能力行：内置目录每行一项，SPI 已注册但不在内置目录的外部名追加为中性行。
     *
     * @return 不可变列表（内置顺序优先，外部名按字母序追加）
     */
    public static List<CodecCapability> all() {
        Map<String, CodecCapability> merged = new LinkedHashMap<>(BUILT_IN);
        Set<String> external = new TreeSet<>();
        try {
            for (String name : ServiceProvider.of(Codec.class).getExtensions()) {
                String normalized = name.trim().toLowerCase(Locale.ROOT);
                if (!merged.containsKey(normalized) && !isAlias(normalized)) {
                    external.add(normalized);
                }
            }
        } catch (RuntimeException ignored) {
            // SPI 注册表不可用时只返回内置目录，不让清单接口整体失败
        }
        for (String name : external) {
            merged.put(name, new CodecCapability(name, List.of(), false, Direction.BIDIRECTIONAL,
                    "外部 SPI 实现，密钥形状以该实现说明为准", "", false, false, false, false, null,
                    Recommendation.NEUTRAL, "外部扩展算法（仅注册名可见，无内置能力行）；可用性以预检实跑为准"));
        }
        return List.copyOf(merged.values());
    }

    /**
     * 按类型名或别名查能力行（大小写不敏感）。
     *
     * @param type 类型名或别名
     * @return 能力行；未登记返回 {@code null}
     */
    public static CodecCapability capability(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String name = type.trim().toLowerCase(Locale.ROOT);
        CodecCapability direct = BUILT_IN.get(name);
        if (direct != null) {
            return direct;
        }
        for (CodecCapability row : BUILT_IN.values()) {
            if (row.aliases().contains(name)) {
                return row;
            }
        }
        // 外部扩展：注册表里有才回中性行，否则视为未知算法
        try {
            if (ServiceProvider.of(Codec.class).isSupport(name)) {
                return new CodecCapability(name, List.of(), false, Direction.BIDIRECTIONAL,
                        "外部 SPI 实现，密钥形状以该实现说明为准", "", false, false, false, false, null,
                        Recommendation.NEUTRAL, "外部扩展算法（仅注册名可见，无内置能力行）");
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    /**
     * 是否已登记（内置或 SPI 注册）。
     *
     * @param type 类型名
     * @return 已登记返回 true
     */
    public static boolean supports(String type) {
        return capability(type) != null;
    }

    /**
     * 已注册算法名集合（SPI 实时口径，大写，与 {@code getExtensions()} 同源）。
     *
     * @return 规范化大写名集合
     */
    public static Set<String> registeredNames() {
        try {
            return Set.copyOf(ServiceProvider.of(Codec.class).getExtensions());
        } catch (RuntimeException ignored) {
            return Set.of();
        }
    }

    private static void register(CodecCapability row) {
        BUILT_IN.put(row.type(), row);
    }

    private static boolean isAlias(String name) {
        for (CodecCapability row : BUILT_IN.values()) {
            if (row.aliases().contains(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 仅供测试探针的目录快照（不对外承诺顺序）。
     */
    static List<CodecCapability> builtInRows() {
        return new ArrayList<>(BUILT_IN.values());
    }
}
