// A20/A30/A31: 预检样本与文案含协议常量，属非业务魔法值场景。
package com.chua.common.support.lang.algorithm.crypto;

import com.chua.common.support.utils.StringUtils;

import java.util.Locale;

/**
 * Codec 装配预检门户：启动期一次调用，回答「这个算法在当前进程里真能不能用」。
 *
 * <p>{@link Codec#build(String, String)} 的构建成功不等于可用——SM4 的 bc 提供者缺失时
 * 构建照样成功、首次编码才抛 {@link IllegalStateException}。本门户把「构建 + 密钥形状校验 +
 * 一次最小往返」收口成一次调用，结论落 {@link CodecPrecheckResult}，失败给稳定错误码与补救指引。</p>
 *
 * <p>keylog 的方向拆分需要特殊处理：client 只能加密、server 只能解密，单实例往返不成立。
 * 预检按绑定串角色自动补对侧（client 配 {@code server:} 缺失时只校验构建与针校验，
 * pair 直接自往返），server 配 client 缺失时同理。样本明文只用于自检，不落日志原文。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class CodecPrecheck {

    /**
     * 自检样本明文（固定、无敏感信息，仅验往返一致性）。
     */
    private static final String PROBE_TEXT = "codec-precheck";

    private CodecPrecheck() {
    }

    /**
     * 预检指定算法在当前传入密钥下是否可用（不抛异常）。
     *
     * @param type 类型名（大小写不敏感；空白按 {@link Codec#build} 口径回落 aes）
     * @param key  密钥（按算法口径；hex 可为 null）
     * @return 预检结论
     */
    public static CodecPrecheckResult check(String type, String key) {
        return check(type, key, false);
    }

    /**
     * 带指纹门禁预检（{@code key == null} 按 {@link Codec#build} 口径回落 aes）。
     *
     * <p>{@code requirePin=true} 时 keylog 的 {@code client:} 绑定强制要求 {@code #指纹} 段，
     * 缺失直接判 {@link CodecErrorCode#PIN_REQUIRED}，不进入往返；其余算法忽略该参数。</p>
     *
     * @param type       类型名（大小写不敏感；空白按 {@link Codec#build} 口径回落 aes）
     * @param key        密钥（按算法口径；hex 可为 null）
     * @param requirePin keylog 客户端是否强制指纹钉死（生产门禁）
     * @return 预检结论
     */
    public static CodecPrecheckResult check(String type, String key, boolean requirePin) {
        String name = StringUtils.isBlank(type) ? "aes" : type.trim().toLowerCase(Locale.ROOT);
        CodecCapability capability = CodecCapabilityRegistry.capability(name);
        long now = System.currentTimeMillis();

        if (capability == null) {
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.UNKNOWN_TYPE,
                    CodecErrorCode.UNKNOWN_TYPE,
                    "类型未登记: " + type + "；已登记: " + CodecCapabilityRegistry.registeredNames(),
                    null, now);
        }

        if (requirePin && "keylog".equals(capability.type()) && "client".equals(keyRole(key))) {
            String material = key.substring(key.indexOf(':') + 1).trim();
            if (!material.contains("#")) {
                return new CodecPrecheckResult(name, CodecPrecheckResult.Status.INVALID_KEY,
                        CodecErrorCode.PIN_REQUIRED,
                        "keylog 生产模式强制指纹钉死：client:<公钥hex> 必须带 #指纹 段，裸公钥仅测试配置可显式放行",
                        capability, now);
            }
        }

        Codec codec;
        try {
            codec = Codec.build(name, key);
        } catch (CodecException e) {
            return mapBuildFailure(name, capability, now, e);
        } catch (IllegalArgumentException e) {
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.INVALID_KEY,
                    CodecErrorCode.INVALID_KEY, String.valueOf(e.getMessage()), capability, now);
        } catch (RuntimeException e) {
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.INVALID_KEY,
                    CodecErrorCode.INVALID_KEY, "构建失败: " + e.getMessage(), capability, now);
        }

        // keylog 方向拆分：server-only / client-only 无法自往返，按角色补对侧或只验构建
        if ("keylog".equals(capability.type())) {
            return checkKeylog(name, key, codec, capability, now);
        }

        try {
            String frame = codec.encodeHex(PROBE_TEXT);
            String restored = codec.decodeHex(frame);
            if (!PROBE_TEXT.equals(restored)) {
                return new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                        CodecErrorCode.DECRYPT_FAILED,
                        "往返不一致：加密后解密未还原原文", capability, now);
            }
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.OK, null,
                    "构建与最小往返通过", capability, now);
        } catch (CodecException e) {
            return mapRoundtripFailure(name, capability, now, e);
        } catch (IllegalStateException e) {
            String message = String.valueOf(e.getMessage());
            if (message.contains("提供") || message.contains("utils-support-jdk15on-starter")) {
                return new CodecPrecheckResult(name, CodecPrecheckResult.Status.PROVIDER_MISSING,
                        CodecErrorCode.PROVIDER_MISSING,
                        message + "；补依赖后重启生效", capability, now);
            }
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                    CodecErrorCode.ENCRYPT_FAILED, message, capability, now);
        } catch (RuntimeException e) {
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                    CodecErrorCode.ENCRYPT_FAILED, "往返失败: " + e.getMessage(), capability, now);
        }
    }

    /**
     * 预检并在可用时返回构建好的编解码器；不可用时抛带错误码的 {@link CodecException}。
     *
     * @param type 类型名
     * @param key  密钥
     * @return 通过预检的编解码器
     * @throws CodecException 预检不通过（携带 {@link CodecErrorCode}）
     */
    public static Codec buildChecked(String type, String key) {
        return buildChecked(type, key, false);
    }

    /**
     * 带门禁预检构建（见 {@link #check(String, String, boolean)}）。
     *
     * @param type       类型名
     * @param key        密钥
     * @param requirePin keylog 客户端是否强制指纹钉死（生产门禁）
     * @return 通过预检的编解码器
     * @throws CodecException 预检不通过（携带 {@link CodecErrorCode}）
     */
    public static Codec buildChecked(String type, String key, boolean requirePin) {
        CodecPrecheckResult result = check(type, key, requirePin);
        if (result.available()) {
            if (requirePin && "keylog".equals(result.type()) && "client".equals(keyRole(key))) {
                return new KeyLogCodec().requirePin().key(key);
            }
            return Codec.build(result.type(), key);
        }
        CodecErrorCode code = result.errorCode() == null ? CodecErrorCode.INVALID_KEY : result.errorCode();
        throw new CodecException(code, "算法预检不通过[" + result.type() + "]: " + result.detail());
    }

    private static CodecPrecheckResult checkKeylog(String name, String key, Codec codec,
                                                   CodecCapability capability, long now) {
        String role = keyRole(key);
        try {
            if ("client".equals(role)) {
                String frame = codec.encodeHex(PROBE_TEXT);
                if (frame == null || !frame.startsWith("k2:")) {
                    return new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                            CodecErrorCode.ENCRYPT_FAILED, "keylog client 加密帧形状不符", capability, now);
                }
                return new CodecPrecheckResult(name, CodecPrecheckResult.Status.OK, null,
                        "client 构建与加密帧通过（公钥路径，解密需 server 私钥对侧验证）", capability, now);
            }
            if ("server".equals(role)) {
                // server-only 只能解密且私钥须与发送方公钥成对。用被测私钥与一对临时公钥
                // 做真实 X25519 协商：协商成功证明私钥材料可参与 ECDH（构建期已验可解析），
                // 不拿「与任意临时对不对版」冒充不可用。完整互通由 pair 往返覆盖。
                String privateHex = key.substring(key.indexOf(':') + 1).trim();
                boolean agreementOk = KeyLogCodec.privateKeyAgrees(privateHex);
                if (!agreementOk) {
                    return new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                            CodecErrorCode.DECRYPT_FAILED, "keylog server 私钥无法参与 X25519 协商", capability, now);
                }
                return new CodecPrecheckResult(name, CodecPrecheckResult.Status.OK, null,
                        "server 私钥可参与 X25519 协商（解密路径需与之成对的 client 公钥，pair 往返另验）", capability, now);
            }
            // pair：自往返
            String frame = codec.encodeHex(PROBE_TEXT);
            String restored = codec.decodeHex(frame);
            if (!PROBE_TEXT.equals(restored)) {
                return new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                        CodecErrorCode.DECRYPT_FAILED, "keylog pair 往返不一致", capability, now);
            }
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.OK, null,
                    "pair 双向往返通过", capability, now);
        } catch (RuntimeException e) {
            return new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                    CodecErrorCode.DECRYPT_FAILED, "keylog 预检失败: " + e.getMessage(), capability, now);
        }
    }

    private static String keyRole(String key) {
        if (key == null) {
            return "";
        }
        String trimmed = key.trim();
        int colon = trimmed.indexOf(':');
        return colon < 0 ? "" : trimmed.substring(0, colon).toLowerCase(Locale.ROOT);
    }

    private static CodecPrecheckResult mapBuildFailure(String name, CodecCapability capability,
                                                         long now, CodecException e) {
        CodecErrorCode code = e.errorCode() == null ? CodecErrorCode.INVALID_KEY : e.errorCode();
        return switch (code) {
            case UNKNOWN_TYPE -> new CodecPrecheckResult(name, CodecPrecheckResult.Status.UNKNOWN_TYPE,
                    code, e.getMessage(), capability, now);
            case PROVIDER_MISSING -> new CodecPrecheckResult(name, CodecPrecheckResult.Status.PROVIDER_MISSING,
                    code, e.getMessage(), capability, now);
            default -> new CodecPrecheckResult(name, CodecPrecheckResult.Status.INVALID_KEY,
                    code, e.getMessage(), capability, now);
        };
    }

    private static CodecPrecheckResult mapRoundtripFailure(String name, CodecCapability capability,
                                                             long now, CodecException e) {
        CodecErrorCode code = e.errorCode() == null ? CodecErrorCode.ENCRYPT_FAILED : e.errorCode();
        return switch (code) {
            case PROVIDER_MISSING -> new CodecPrecheckResult(name, CodecPrecheckResult.Status.PROVIDER_MISSING,
                    code, e.getMessage(), capability, now);
            case DECRYPT_FAILED -> new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                    code, e.getMessage(), capability, now);
            default -> new CodecPrecheckResult(name, CodecPrecheckResult.Status.ROUNDTRIP_FAILED,
                    code, e.getMessage(), capability, now);
        };
    }
}
