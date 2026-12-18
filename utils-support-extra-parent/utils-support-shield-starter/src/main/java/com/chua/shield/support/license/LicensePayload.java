package com.chua.shield.support.license;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.machine.MachineFingerprint;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 许可证载荷：换机器判定所需的最小信息。
 *
 * <p>只保存目标机器指纹的 SHA-256 标签，不保存 MAC、主机名等原文。</p>
 *
 * <pre>
 * version(1) | UTF appId | long issuedAt | long notAfter(0=永不过期) | int count | UTF binding*
 * </pre>
 */
public record LicensePayload(String appId, long issuedAt, long notAfter, List<String> bindings) {

    /** 载荷硬上限，防止被篡改的文件撑爆内存。 */
    public static final int MAX_BYTES = 8192;

    private static final byte VERSION = 1;
    private static final int MAX_BINDINGS = 8;

    public LicensePayload {
        if (appId == null || appId.isBlank()) {
            throw new IllegalArgumentException("appId 不能为空");
        }
        if (issuedAt <= 0) {
            throw new IllegalArgumentException("issuedAt 非法");
        }
        if (bindings == null || bindings.isEmpty() || bindings.size() > MAX_BINDINGS) {
            throw new IllegalArgumentException("bindings 数量必须在 1..8");
        }
        List<String> copy = new ArrayList<>(bindings.size());
        for (String binding : bindings) {
            copy.add(normalize(binding));
        }
        bindings = List.copyOf(copy);
    }

    /**
     * 当前机器标签是否被许可证接受；{@code portable} 表示不绑定机器。
     */
    public boolean accepts(String label) {
        if (bindings.contains(MachineFingerprint.PORTABLE)) {
            return true;
        }
        return label != null && bindings.contains(label.toLowerCase(java.util.Locale.ROOT));
    }

    public boolean expired(long now) {
        return notAfter > 0 && now > notAfter;
    }

    public byte[] encode() {
        try (ByteArrayOutputStream buffer = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeByte(VERSION);
            out.writeUTF(appId);
            out.writeLong(issuedAt);
            out.writeLong(notAfter);
            out.writeInt(bindings.size());
            for (String binding : bindings) {
                out.writeUTF(binding);
            }
            out.flush();
            byte[] data = buffer.toByteArray();
            if (data.length > MAX_BYTES) {
                throw new IllegalArgumentException("许可证载荷过大");
            }
            return data;
        } catch (IOException e) {
            throw new IllegalStateException("许可证载荷编码失败", e);
        }
    }

    public static LicensePayload decode(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_BYTES) {
            throw new ShieldException("许可证载荷长度非法（license payload size）");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw))) {
            byte version = in.readByte();
            if (version != VERSION) {
                throw new ShieldException("许可证版本不支持（license version=" + version + "）");
            }
            String appId = in.readUTF();
            long issuedAt = in.readLong();
            long notAfter = in.readLong();
            int count = in.readInt();
            if (count <= 0 || count > MAX_BINDINGS) {
                throw new ShieldException("许可证绑定数量非法（license bindings=" + count + "）");
            }
            List<String> bindings = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                bindings.add(in.readUTF());
            }
            return new LicensePayload(appId, issuedAt, notAfter, bindings);
        } catch (IOException e) {
            throw new ShieldException("许可证载荷损坏（license payload is corrupt）", e);
        } catch (IllegalArgumentException e) {
            throw new ShieldException("许可证载荷非法：" + e.getMessage(), e);
        }
    }

    private static String normalize(String binding) {
        if (binding == null) {
            throw new IllegalArgumentException("binding 不能为空");
        }
        String value = binding.trim().toLowerCase(java.util.Locale.ROOT);
        if (MachineFingerprint.PORTABLE.equals(value)) {
            return value;
        }
        if (value.length() != 64) {
            throw new IllegalArgumentException("binding 必须是 64 位十六进制指纹：" + binding);
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.digit(value.charAt(i), 16) < 0) {
                throw new IllegalArgumentException("binding 必须是 64 位十六进制指纹：" + binding);
            }
        }
        return value;
    }
}
