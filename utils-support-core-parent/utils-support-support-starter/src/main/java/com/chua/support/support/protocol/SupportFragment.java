package com.chua.support.support.protocol;

import java.util.Arrays;

/**
 * 源码分片：服务端按清单下发的一段连续字节，客户端按序号拼回整源。
 *
 * <p>每个分片自带 SHA-256，传输中被篡改或截断在重组前即被拒绝，不必等整源校验；
 * 分片内容为加密帧解开后的明文片段（传输加密由 TcpServer/TcpClient 的 keylog
 * 流式加密承担，本层不接触密文）。</p>
 *
 * @param objectId  对象标识
 * @param version   所属清单版本号
 * @param index     分片序号（从 0 开始）
 * @param data      分片字节（紧凑构造器已防御拷贝）
 * @param sha256    分片 SHA-256 十六进制
 */
public record SupportFragment(
        String objectId,
        long version,
        int index,
        byte[] data,
        String sha256
) {

    /**
     * 紧凑构造器：归一并防御拷贝，校验分片哈希与内容一致。
     *
     * @throws IllegalArgumentException 字段非法时
     */
    public SupportFragment {
        if (objectId == null || objectId.isBlank()) {
            throw new IllegalArgumentException("objectId 不能为空");
        }
        objectId = objectId.trim();
        if (version < 1) {
            throw new IllegalArgumentException("version 必须从 1 开始: " + version);
        }
        if (index < 0) {
            throw new IllegalArgumentException("index 不能为负数: " + index);
        }
        data = data == null ? new byte[0] : Arrays.copyOf(data, data.length);
        if (sha256 == null || sha256.isBlank()) {
            sha256 = SupportManifest.sha256Hex(data);
        }
        sha256 = sha256.trim().toLowerCase(java.util.Locale.ROOT);
        if (!SupportManifest.sha256Hex(data).equals(sha256)) {
            throw new IllegalArgumentException("分片哈希与内容不一致: objectId=" + objectId + " index=" + index);
        }
    }

    /**
     * 按清单元数据从整源切出一个分片。
     *
     * @param manifest    所属清单
     * @param sourceBytes 完整源码字节
     * @param index       分片序号
     * @return 分片
     */
    public static SupportFragment slice(SupportManifest manifest, byte[] sourceBytes, int index) {
        int[] range = manifest.fragmentRange(index);
        byte[] slice = Arrays.copyOfRange(sourceBytes, range[0], range[1]);
        return new SupportFragment(manifest.objectId(), manifest.version(), index, slice,
                SupportManifest.sha256Hex(slice));
    }

    /**
     * 分片是否属于指定清单（同对象同版本）。
     *
     * @param manifest 清单
     * @return 属于返回 true
     */
    public boolean belongsTo(SupportManifest manifest) {
        return manifest != null
                && manifest.objectId().equals(objectId)
                && manifest.version() == version
                && index < manifest.fragmentCount();
    }

    /**
     * 分片哈希是否与内容一致（紧凑构造器已保证，此处供跨层二次校验）。
     *
     * @return 一致返回 true
     */
    public boolean verify() {
        return SupportManifest.sha256Hex(data).equals(sha256);
    }

    /**
     * 返回分片字节副本，防外部改写污染已组装状态。
     *
     * @return 字节副本
     */
    public byte[] bytes() {
        return Arrays.copyOf(data, data.length);
    }

    @Override
    public byte[] data() {
        return Arrays.copyOf(data, data.length);
    }
}
