// A20/A30/A31: 能力字段含算法方向/前缀等协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.crypto;

import java.util.List;

/**
 * 单个算法的能力描述（{@link CodecCapabilityRegistry} 的行数据）。
 *
 * <p>字段只描述「这个算法是什么、怎么喂密钥、方向与兼容口径」，不承载可用性结论——
 * 提供者是否真可用必须经 {@link CodecPrecheck#check(String, String)} 实跑预检，
 * 能力清单与预检结果是两个独立维度，禁止拿能力行冒充“已可用”。</p>
 *
 * @param type                规范类型名（小写，如 {@code aes-gcm}）
 * @param aliases             别名（与 {@code type} 同实现的其他名，不含 type 自身）
 * @param stream              是否同时提供 {@link StreamCodec} 实现
 * @param direction           加密/解密方向口径（见 {@link Direction}）
 * @param keyShape            密钥材料形状说明（供配置校验与页面表单提示）
 * @param framePrefix         密文帧前缀（无前缀时为空串）
 * @param randomIv            每次加密是否使用新随机 IV（同明文两次密文是否不同）
 * @param authenticated       是否带认证标签（篡改必失败）
 * @param legacyRead          是否兼容读取历史帧格式（只读不写）
 * @param requiresHandshake   流式使用时是否需要握手（消息级恒 false）
 * @param requiresProvider    必需的可选 SPI 提供者名（无则 null）
 * @param recommended         配置推荐口径（新增业务是否推荐，见 {@link Recommendation}）
 * @param note                兼容与安全口径的简述
 */
public record CodecCapability(
        String type,
        List<String> aliases,
        boolean stream,
        Direction direction,
        String keyShape,
        String framePrefix,
        boolean randomIv,
        boolean authenticated,
        boolean legacyRead,
        boolean requiresHandshake,
        String requiresProvider,
        Recommendation recommended,
        String note) {

    /**
     * 紧凑构造器：字符串与集合做防御归一，空别名归一为空列表。
     */
    public CodecCapability {
        type = type == null ? "" : type.trim().toLowerCase();
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        direction = direction == null ? Direction.BIDIRECTIONAL : direction;
        keyShape = keyShape == null ? "" : keyShape;
        framePrefix = framePrefix == null ? "" : framePrefix;
        recommended = recommended == null ? Recommendation.NEUTRAL : recommended;
        note = note == null ? "" : note;
    }

    /**
     * 方向口径。
     */
    public enum Direction {
        /**
         * 同一把密钥既可加密又可解密（对称口令类）。
         */
        BIDIRECTIONAL,
        /**
         * 客户端只加密、服务端只解密（keylog 消息级 client/server 拆分）。
         */
        ASYMMETRIC_SPLIT,
        /**
         * 双向但两侧密钥材料不同、握手协商会话密钥（keylog 流式）。
         */
        HANDSHAKE_BIDIRECTIONAL,
        /**
         * 不是加密，仅编码（hex）。
         */
        ENCODING_ONLY
    }

    /**
     * 配置推荐口径：给宿主默认选择与页面排序用，不替代安全评审。
     */
    public enum Recommendation {
        /**
         * 新增业务推荐使用。
         */
        RECOMMENDED,
        /**
         * 仅兼容既有线协议，新增业务不要选。
         */
        LEGACY_ONLY,
        /**
         * 无明确推荐（测试/回包等专用场景）。
         */
        NEUTRAL
    }
}
