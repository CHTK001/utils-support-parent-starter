package com.chua.support.support.protocol;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/**
 * 对象清单：一次完整源码的元数据，服务端发布、客户端校验的权威依据。
 *
 * <p>清单与源码分片一起下发：客户端先验清单签名与整源哈希，再按分片序号重组源码，
 * 最后才交给 ScriptMarker 创建对象。{@code version} 必须单调递增，客户端拒绝
 * 不高于当前版本的清单，防止旧版回放；{@code sourceSha256} 校验重组结果完整性。</p>
 *
 * @param objectId      对象标识，客户端侧登记的唯一键
 * @param version       单调递增版本号，从 1 开始
 * @param sourceLength  源码总字节数（UTF-8）
 * @param fragmentCount 分片数
 * @param fragmentSize  分片大小（字节），最后一片可以不足
 * @param sourceSha256  整源 SHA-256 十六进制
 * @param issuedAt      签发时间（毫秒），用于过期窗口判定
 * @param signature     清单 HMAC 签名（十六进制），空字符串表示未签名
 */
public record SupportManifest(
        String objectId,
        long version,
        int sourceLength,
        int fragmentCount,
        int fragmentSize,
        String sourceSha256,
        long issuedAt,
        String signature
) {

    /** 清单格式版本，与协议帧头共同构成版本协商依据。 */
    public static final int FORMAT_VERSION = 1;

    /**
     * 紧凑构造器：字段归一与合法性校验，先 fail-closed 再进入协议。
     *
     * @throws IllegalArgumentException 字段非法时
     */
    public SupportManifest {
        if (objectId == null || objectId.isBlank()) {
            throw new IllegalArgumentException("objectId 不能为空");
        }
        objectId = objectId.trim();
        if (version < 1) {
            throw new IllegalArgumentException("version 必须从 1 开始: " + version);
        }
        if (sourceLength < 0) {
            throw new IllegalArgumentException("sourceLength 不能为负数: " + sourceLength);
        }
        if (fragmentCount < 0) {
            throw new IllegalArgumentException("fragmentCount 不能为负数: " + fragmentCount);
        }
        int expectedFragments = sourceLength == 0 ? 0 : (int) (((long) sourceLength + fragmentSize - 1) / fragmentSize);
        if (fragmentCount != expectedFragments) {
            throw new IllegalArgumentException("fragmentCount 与 sourceLength/fragmentSize 不一致: count=" + fragmentCount
                    + " expected=" + expectedFragments + " sourceLength=" + sourceLength + " fragmentSize=" + fragmentSize);
        }
        if (fragmentSize <= 0) {
            throw new IllegalArgumentException("fragmentSize 必须大于 0: " + fragmentSize);
        }
        if (sourceSha256 == null || sourceSha256.isBlank()) {
            throw new IllegalArgumentException("sourceSha256 不能为空");
        }
        sourceSha256 = sourceSha256.trim().toLowerCase(java.util.Locale.ROOT);
        if (signature == null) {
            signature = "";
        }
        signature = signature.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 由源码字节构建清单（签名留空，由服务端在发送前补签）。
     *
     * @param objectId     对象标识
     * @param version      版本号
     * @param sourceBytes  完整源码字节
     * @param fragmentSize 分片大小
     * @param issuedAt     签发时间（毫秒）
     * @return 清单
     */
    public static SupportManifest of(String objectId, long version, byte[] sourceBytes, int fragmentSize, long issuedAt) {
        return of(objectId, version, sourceBytes, fragmentSize, issuedAt, "");
    }

    /**
     * 由源码字节构建清单并补签名。
     *
     * @param objectId     对象标识
     * @param version      版本号
     * @param sourceBytes  完整源码字节
     * @param fragmentSize 分片大小
     * @param issuedAt     签发时间（毫秒）
     * @param signature    清单签名十六进制
     * @return 清单
     */
    public static SupportManifest of(String objectId, long version, byte[] sourceBytes, int fragmentSize, long issuedAt, String signature) {
        int count = sourceBytes.length == 0 ? 0 : (sourceBytes.length + fragmentSize - 1) / fragmentSize;
        return new SupportManifest(objectId, version, sourceBytes.length, count, fragmentSize,
                sha256Hex(sourceBytes), issuedAt, signature);
    }

    /**
     * 计算字节数组的 SHA-256 十六进制。
     *
     * @param bytes 输入字节
     * @return 小写十六进制摘要
     */
    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }

    /**
     * 计算文本的 SHA-256 十六进制（按 UTF-8）。
     *
     * @param text 文本
     * @return 小写十六进制摘要
     */
    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 清单签名原文：除签名本身外的全部字段以固定分隔拼接，改任一字段签名即失效。
     *
     * @return 签名原文
     */
    public String signContent() {
        return FORMAT_VERSION + "|" + objectId + "|" + version + "|" + sourceLength
                + "|" + fragmentCount + "|" + fragmentSize + "|" + sourceSha256 + "|" + issuedAt;
    }

    /**
     * 返回带新签名的清单副本（record 不可变，签名只能通过新建实例写入）。
     *
     * @param newSignature 签名十六进制
     * @return 新清单
     */
    public SupportManifest withSignature(String newSignature) {
        return new SupportManifest(objectId, version, sourceLength, fragmentCount, fragmentSize,
                sourceSha256, issuedAt, newSignature);
    }

    /**
     * 校验源字节与清单声明是否一致（长度 + 哈希双检）。
     *
     * @param sourceBytes 重组后的源码字节
     * @return 一致返回 true
     */
    public boolean matchesSource(byte[] sourceBytes) {
        return sourceBytes != null
                && sourceBytes.length == sourceLength
                && sha256Hex(sourceBytes).equals(sourceSha256);
    }

    /**
     * 是否已过期（签发时间距今超过窗口）。
     *
     * @param nowMillis      当前时刻（毫秒）
     * @param maxAgeMillis   允许最大年龄（毫秒），小于等于 0 表示不校验
     * @return 过期返回 true
     */
    public boolean expired(long nowMillis, long maxAgeMillis) {
        if (maxAgeMillis <= 0) {
            return false;
        }
        long age;
        try {
            age = Math.subtractExact(nowMillis, issuedAt);
        } catch (ArithmeticException overflow) {
            return true;
        }
        return age < 0 || age > maxAgeMillis;
    }

    /**
     * 分片字节在整源中的起止偏移。
     *
     * @param index 分片序号（从 0 开始）
     * @return {start, endExclusive}
     */
    public int[] fragmentRange(int index) {
        int start = index * fragmentSize;
        int end = Math.min(sourceLength, start + fragmentSize);
        return new int[]{start, end};
    }

    /**
     * 全部合法分片序号（供客户端重组时定位缺口）。
     *
     * @return 序号列表
     */
    public List<Integer> fragmentIndexes() {
        return java.util.stream.IntStream.range(0, fragmentCount).boxed().toList();
    }
}
