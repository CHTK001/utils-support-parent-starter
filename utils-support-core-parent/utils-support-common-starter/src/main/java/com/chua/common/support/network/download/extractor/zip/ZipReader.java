package com.chua.common.support.network.download.extractor.zip;

import javax.crypto.Mac;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * 自研 ZIP 读取器（纯 JDK）。
 *
 * <p>能力：store/deflate、ZipCrypto 与传统密码校验、WinZip AES（AE-1/2/3）、UTF-8 条目名、
 * Zip64 中央目录、**分卷归档**（{@code pkg.z01..zNN + pkg.zip}，按逻辑偏移读取）。
 * 不引任何三方压缩库；deflate 本身由 {@link Inflater} 完成。</p>
 *
 * <p>安全性：不解析符号链接、不写系统目录——路径校验由调用方（{@link com.chua.common.support.network.download.extractor.ZipExtractor}）
 * 统一做 Zip Slip 检查。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ZipReader implements Closeable {

    private final ZipSource source;
    private final List<ZipEntryMeta> entries;

    /**
     * 打开归档（自动识别分卷）。
     */
    public ZipReader(java.io.File archive) throws IOException {
        this.source = ZipSource.open(archive);
        try {
            this.entries = Collections.unmodifiableList(parseCentralDirectory());
        } catch (IOException | RuntimeException e) {
            source.close();
            throw e;
        }
    }

    /**
     * 中央目录条目（只读）。
     */
    public List<ZipEntryMeta> entries() {
        return entries;
    }

    /**
     * 逻辑流总长度。
     */
    public long size() {
        return source.size();
    }

    /**
     * 打开条目数据流（解压后）；加密条目需要密码。
     */
    public InputStream open(ZipEntryMeta meta) throws IOException {
        return open(meta, null);
    }

    /**
     * 打开条目数据流（解压后）。
     */
    public InputStream open(ZipEntryMeta meta, String password) throws IOException {
        if (meta.directory()) {
            return InputStream.nullInputStream();
        }
        if (meta.encrypted() && (password == null || password.isEmpty())) {
            throw new IOException("条目已加密，未提供密码：" + meta.name());
        }
        long localPosition = meta.localHeaderOffset();
        byte[] local = source.read(localPosition, 30);
        if (ZipFormat.signature(local, 0) != ZipFormat.LOCAL_HEADER && meta.diskNumber() > 0) {
            // 分卷归档里本地头偏移通常「相对条目起始卷」；也有按绝对偏移写的实现，两种都试
            localPosition = source.partStart(meta.diskNumber()) + meta.localHeaderOffset();
            local = source.read(localPosition, 30);
        }
        if (ZipFormat.signature(local, 0) != ZipFormat.LOCAL_HEADER) {
            throw new IOException("本地文件头签名非法（归档可能已损坏）：" + meta.name());
        }
        int nameLength = ZipFormat.u16(local, 26);
        int extraLength = ZipFormat.u16(local, 28);
        long dataOffset = localPosition + 30L + nameLength + extraLength;
        InputStream raw = source.stream(dataOffset, meta.compressedSize());

        InputStream decrypted;
        if (!meta.encrypted()) {
            decrypted = raw;
        } else if (meta.aes()) {
            decrypted = openAes(raw, meta, password);
        } else {
            decrypted = openZipCrypto(raw, meta, password);
        }
        InputStream data = meta.actualMethod() == ZipFormat.METHOD_DEFLATE
                ? new InflaterInputStream(decrypted, new Inflater(true), 8192)
                : decrypted;
        return verifyCrc(data, meta);
    }

    /**
     * 读完整个条目时校验 CRC32（与 JDK {@code ZipFile}/{@code ZipInputStream} 同口径）。
     */
    private static InputStream verifyCrc(InputStream data, ZipEntryMeta meta) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        return new FilterInputStream(data) {
            private boolean verified;

            private void verify() throws IOException {
                if (verified) {
                    return;
                }
                verified = true;
                if (crc.getValue() != meta.crc()) {
                    throw new IOException("ZIP 条目 CRC 校验失败：" + meta.name()
                            + "（期望 " + Long.toHexString(meta.crc())
                            + "，实际 " + Long.toHexString(crc.getValue()) + "）");
                }
            }

            @Override
            public int read() throws IOException {
                int value = super.read();
                if (value < 0) {
                    verify();
                } else {
                    crc.update(value);
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = super.read(buffer, offset, length);
                if (read < 0) {
                    verify();
                } else if (read > 0) {
                    crc.update(buffer, offset, read);
                }
                return read;
            }
        };
    }

    private InputStream openZipCrypto(InputStream raw, ZipEntryMeta meta, String password) throws IOException {
        byte[] header = readFully(raw, ZipCrypto.HEADER_SIZE);
        ZipCrypto crypto = new ZipCrypto(ZipCrypto.passwordBytes(password.toCharArray()));
        byte last = 0;
        for (int i = 0; i < header.length; i++) {
            last = crypto.decrypt(header[i]);
        }
        byte byCrc = (byte) (meta.crc() >>> 24);
        byte byTime = (byte) (meta.dosTime() >>> 8);
        if (last != byCrc && last != byTime) {
            throw new IOException("ZIP 密码错误或归档已损坏：" + meta.name());
        }
        return new FilterInputStream(raw) {
            @Override
            public int read() throws IOException {
                int value = super.read();
                return value < 0 ? -1 : (crypto.decrypt((byte) value) & 0xFF);
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = super.read(buffer, offset, length);
                for (int i = 0; i < read; i++) {
                    buffer[offset + i] = crypto.decrypt(buffer[offset + i]);
                }
                return read;
            }
        };
    }

    private InputStream openAes(InputStream raw, ZipEntryMeta meta, String password) throws IOException {
        int strength = meta.aesStrength();
        if (strength <= 0) {
            throw new IOException("AES 条目缺少 0x9901 extra field：" + meta.name());
        }
        int saltLength = ZipAes.saltLength(strength);
        int keyLength = ZipAes.keyLength(strength);
        byte[] salt = readFully(raw, saltLength);
        byte[] verifier = readFully(raw, ZipAes.VERIFIER_LENGTH);
        byte[] material;
        ZipAes.AesCtr ctr;
        Mac mac;
        try {
            material = ZipAes.keyMaterial(password.toCharArray(), salt, keyLength);
            byte[] expected = ZipAes.verifier(material, keyLength);
            if (!Arrays.equals(expected, verifier)) {
                throw new IOException("ZIP 密码错误：" + meta.name());
            }
            ctr = new ZipAes.AesCtr(ZipAes.encryptionKey(material, keyLength));
            mac = ZipAes.hmac(ZipAes.macKey(material, keyLength));
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("AES 初始化失败：" + e.getMessage(), e);
        }
        long cipherLength = meta.compressedSize() - saltLength - ZipAes.VERIFIER_LENGTH - ZipAes.AUTH_LENGTH;
        if (cipherLength < 0) {
            throw new IOException("AES 条目长度非法：" + meta.name());
        }
        return new InputStream() {
            private long remaining = cipherLength;
            private boolean verified;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int read = read(one, 0, 1);
                return read <= 0 ? -1 : (one[0] & 0xFF);
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                if (remaining > 0) {
                    int want = (int) Math.min(length, remaining);
                    int read = raw.read(buffer, offset, want);
                    if (read <= 0) {
                        throw new IOException("AES 条目数据提前结束：" + meta.name());
                    }
                    mac.update(buffer, offset, read);
                    try {
                        ctr.xor(buffer, offset, read);
                    } catch (java.security.GeneralSecurityException e) {
                        throw new IOException("AES 解密失败：" + e.getMessage(), e);
                    }
                    remaining -= read;
                    return read;
                }
                if (!verified) {
                    verified = true;
                    byte[] actual = readFully(raw, ZipAes.AUTH_LENGTH);
                    byte[] expected = Arrays.copyOfRange(mac.doFinal(), 0, ZipAes.AUTH_LENGTH);
                    if (!Arrays.equals(actual, expected)) {
                        throw new IOException("ZIP AES 认证失败（密码错误或数据被篡改）：" + meta.name());
                    }
                }
                return -1;
            }
        };
    }

    private static byte[] readFully(InputStream input, int length) throws IOException {
        byte[] buffer = new byte[length];
        int read = 0;
        while (read < length) {
            int current = input.read(buffer, read, length - read);
            if (current < 0) {
                throw new IOException("归档数据提前结束（期望 " + length + " 字节，实际 " + read + "）");
            }
            read += current;
        }
        return buffer;
    }

    private List<ZipEntryMeta> parseCentralDirectory() throws IOException {
        long total = source.size();
        if (total < 22) {
            throw new IOException("不是有效的 ZIP（文件过短）");
        }
        int tailLength = (int) Math.min(total, 65557);
        long tailOffset = total - tailLength;
        byte[] tail = source.read(tailOffset, tailLength);
        int eocd = -1;
        for (int i = tailLength - 22; i >= 0; i--) {
            if (ZipFormat.signature(tail, i) == ZipFormat.END_OF_CENTRAL) {
                eocd = i;
                break;
            }
        }
        if (eocd < 0) {
            throw new IOException("不是有效的 ZIP（找不到中央目录结束标记）");
        }
        long eocdPosition = tailOffset + eocd;
        long entryCount = ZipFormat.u16(tail, eocd + 10);
        long cdOffset = ZipFormat.u32(tail, eocd + 16);
        // EOCD: 4=本盘号，6=CD 起始盘号，8/10=条目数，12=CD 大小，16=CD 偏移，20=注释长度
        int cdDisk = ZipFormat.u16(tail, eocd + 6);
        if (entryCount == 0xFFFFL || cdOffset == 0xFFFFFFFFL) {
            long[] zip64 = readZip64(eocdPosition);
            if (zip64 != null) {
                entryCount = zip64[0];
                cdOffset = zip64[2];
                cdDisk = (int) zip64[3];
            }
        }
        // 规范里 CD 偏移是「相对 CD 起始卷」的；单卷（disk 0）时它就是绝对偏移。
        // 也存在按绝对偏移写的实现，两种都接受：谁在记录的位置上出现 CD 签名就用谁。
        long absoluteByDisk = cdDisk > 0 ? source.partStart(cdDisk) + cdOffset : -1;
        long absolute = cdOffset;
        if (absolute + 4 <= total && ZipFormat.signature(source.read(absolute, 4), 0) != ZipFormat.CENTRAL_HEADER
                && absoluteByDisk >= 0 && absoluteByDisk + 4 <= total
                && ZipFormat.signature(source.read(absoluteByDisk, 4), 0) == ZipFormat.CENTRAL_HEADER) {
            absolute = absoluteByDisk;
        }
        cdOffset = absolute;
        if (cdOffset < 0 || cdOffset >= total) {
            throw new IOException("中央目录偏移非法：" + cdOffset);
        }

        List<ZipEntryMeta> result = new ArrayList<>((int) Math.min(entryCount, 4096));
        long position = cdOffset;
        for (long index = 0; index < entryCount; index++) {
            byte[] header = source.read(position, 46);
            if (ZipFormat.signature(header, 0) != ZipFormat.CENTRAL_HEADER) {
                throw new IOException("中央目录条目签名非法（index=" + index + "）");
            }
            int flags = ZipFormat.u16(header, 8);
            int method = ZipFormat.u16(header, 10);
            int dosTime = ZipFormat.u16(header, 12);
            long crc = ZipFormat.u32(header, 16);
            long compressedSize = ZipFormat.u32(header, 20);
            long size = ZipFormat.u32(header, 24);
            int nameLength = ZipFormat.u16(header, 28);
            int extraLength = ZipFormat.u16(header, 30);
            int commentLength = ZipFormat.u16(header, 32);
            int diskNumber = ZipFormat.u16(header, 34);
            long localOffset = ZipFormat.u32(header, 42);

            byte[] nameBytes = source.read(position + 46, nameLength);
            byte[] extra = extraLength == 0 ? new byte[0] : source.read(position + 46 + nameLength, extraLength);
            String name = decodeName(nameBytes, flags);

            int aesStrength = 0;
            int aesMethod = method;
            int extraPosition = 0;
            while (extraPosition + 4 <= extra.length) {
                int id = ZipFormat.u16(extra, extraPosition);
                int length = ZipFormat.u16(extra, extraPosition + 2);
                int dataPosition = extraPosition + 4;
                if (dataPosition + length > extra.length) {
                    break;
                }
                if (id == ZipFormat.EXTRA_ZIP64) {
                    int cursor = dataPosition;
                    if (size == 0xFFFFFFFFL && cursor + 8 <= dataPosition + length) {
                        size = ZipFormat.u64(extra, cursor);
                        cursor += 8;
                    }
                    if (compressedSize == 0xFFFFFFFFL && cursor + 8 <= dataPosition + length) {
                        compressedSize = ZipFormat.u64(extra, cursor);
                        cursor += 8;
                    }
                    if (localOffset == 0xFFFFFFFFL && cursor + 8 <= dataPosition + length) {
                        localOffset = ZipFormat.u64(extra, cursor);
                    }
                } else if (id == ZipFormat.EXTRA_AES && length >= 7) {
                    aesStrength = extra[dataPosition + 4] & 0xFF;
                    aesMethod = ZipFormat.u16(extra, dataPosition + 5);
                }
                extraPosition = dataPosition + length;
            }

            result.add(new ZipEntryMeta(name, flags, method, crc, compressedSize, size, dosTime,
                    localOffset, aesStrength, aesMethod, diskNumber,
                    commentLength == 0 ? "" : decodeName(
                            source.read(position + 46 + nameLength + extraLength, commentLength), 0),
                    extra,
                    ZipFormat.u32(header, 38),
                    ZipFormat.u16(header, 4),
                    ZipFormat.u16(header, 36)));
            position += 46L + nameLength + extraLength + commentLength;
        }
        return result;
    }

    private long[] readZip64(long eocdPosition) throws IOException {
        if (eocdPosition < 20) {
            return null;
        }
        byte[] locator = source.read(eocdPosition - 20, 20);
        if (ZipFormat.signature(locator, 0) != ZipFormat.ZIP64_LOCATOR) {
            return null;
        }
        long zip64Offset = ZipFormat.u64(locator, 8);
        if (zip64Offset < 0 || zip64Offset + 56 > source.size()) {
            return null;
        }
        byte[] record = source.read(zip64Offset, 56);
        if (ZipFormat.signature(record, 0) != ZipFormat.ZIP64_END) {
            return null;
        }
        // {条目数, CD 大小, CD 偏移, CD 起始卷号}
        return new long[]{ZipFormat.u64(record, 32), ZipFormat.u64(record, 40),
                ZipFormat.u64(record, 48), ZipFormat.u32(record, 20)};
    }

    /**
     * 条目名解码：有 UTF-8 标志按 UTF-8 严格解码，否则先用 UTF-8、失败回退 ISO-8859-1。
     */
    private static String decodeName(byte[] name, int flags) {
        if ((flags & ZipFormat.FLAG_UTF8) != 0) {
            return strictUtf8(name);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(name))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(name, StandardCharsets.ISO_8859_1);
        }
    }

    private static String strictUtf8(byte[] name) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(name))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(name, StandardCharsets.ISO_8859_1);
        }
    }

    @Override
    public void close() throws IOException {
        source.close();
    }

    /**
     * 读一个条目的全部字节（测试/小文件便捷入口）。
     */
    public byte[] readAll(ZipEntryMeta meta, String password) throws IOException {
        try (InputStream input = open(meta, password)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer, 0, buffer.length)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }
}
