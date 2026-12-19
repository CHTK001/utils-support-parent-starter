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
 * <p>能力：store/deflate、ZipCrypto 与传统密码校验、WinZip AES（AE-1/2/3）、UTF-8 或指定字符集
 * （{@link #ZipReader(java.io.File, java.nio.charset.Charset)}）条目名/注释、CRC 校验、
 * Zip64 中央目录、**分卷归档**（{@code pkg.z01..zNN + pkg.zip}，按逻辑偏移读取）、
 * **前置数据**（自解压头等前导字节，自动按 CD 实际位置修正本地头偏移）。
 * 未知压缩方法在打开时即拒绝，EOCD 注释中出现 {@code PK\x05\x06} 不会误判。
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
    private final java.nio.charset.Charset charset;
    /**
     * 归档前导字节长度（自解压头等附加在 ZIP 之前的字节；CD 记的本地头偏移要加它才定位得到）
     */
    private long baseOffset;

    /**
     * 归档注释（EOCD 注释字段，无注释时为空串）
     */
    private String archiveComment = "";

    /**
     * 打开归档（自动识别分卷）。
     */
    public ZipReader(java.io.File archive) throws IOException {
        this(archive, null);
    }

    /**
     * 打开归档并指定条目名/注释解码字符集（对应 JDK {@code ZipFile(File, Charset)}）。
     * <p>传 null 用默认策略：UTF-8 标志位按 UTF-8，否则先试 UTF-8、失败回退 ISO-8859-1。</p>
     */
    public ZipReader(java.io.File archive, java.nio.charset.Charset charset) throws IOException {
        this.charset = charset;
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
     * 归档注释（与 JDK {@code ZipFile#getComment()} 同口径：EOCD 注释字段，按 UTF-8 / GBK 回退解码）。
     *
     * @return 注释文本；没有注释时为空串
     */
    public String comment() {
        return archiveComment;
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
        long localPosition = baseOffset + meta.localHeaderOffset();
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
                // AES 条目按规范不写 CRC（zip4j/部分工具留 0），此时只靠 AES 的 HMAC 认证
                if (meta.crc() == 0) {
                    return;
                }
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
        byte byTime = (byte) ((meta.dosTime() & 0xFFFF) >>> 8);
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
            if (ZipFormat.signature(tail, i) == ZipFormat.END_OF_CENTRAL
                    && i + 22 + ZipFormat.u16(tail, i + 20) == tailLength) {
                // 与 JDK ZipFile 同口径：EOCD 的注释长度必须正好顶到文件末尾，
                // 注释内容里出现 PK\\x05\\x06 字节时不能把它误当 EOCD
                eocd = i;
                break;
            }
        }
        if (eocd < 0) {
            throw new IOException("不是有效的 ZIP（找不到中央目录结束标记）");
        }
        long eocdPosition = tailOffset + eocd;
        int commentLengthAtEocd = ZipFormat.u16(tail, eocd + 20);
        if (commentLengthAtEocd > 0) {
            int commentStart = eocd + 22;
            int commentEnd = Math.min(tailLength, commentStart + commentLengthAtEocd);
            if (commentEnd > commentStart) {
                this.archiveComment = decodeName(
                        java.util.Arrays.copyOfRange(tail, commentStart, commentEnd), 0);
            }
        }
        long entryCount = ZipFormat.u16(tail, eocd + 10);
        long cdOffset = ZipFormat.u32(tail, eocd + 16);
        long cdSize = ZipFormat.u32(tail, eocd + 12);
        // EOCD: 4=本盘号，6=CD 起始盘号，8/10=条目数，12=CD 大小，16=CD 偏移，20=注释长度
        int cdDisk = ZipFormat.u16(tail, eocd + 6);
        long zip64RecordPosition = -1;
        if (entryCount == 0xFFFFL || cdOffset == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL) {
            long[] zip64 = readZip64(eocdPosition);
            if (zip64 != null) {
                entryCount = zip64[0];
                cdSize = zip64[1];
                cdOffset = zip64[2];
                cdDisk = (int) zip64[3];
                zip64RecordPosition = zip64[4];
            }
        }
        // 规范里 CD 偏移是「相对 CD 起始卷」的；单卷（disk 0）时它就是绝对偏移。
        // 也存在按绝对偏移写的实现，两种都接受：谁在记录的位置上出现 CD 签名就用谁。
        long absoluteByDisk = cdDisk > 0 ? source.partStart(cdDisk) + cdOffset : -1;
        long absolute = cdOffset;
        if (source.partCount() == 1) {
            // 对齐 JDK ZipFile：支持前置数据（自解压头/附加前导字节）——CD 实际起于
            // eocd/zip64 记录之前 cdSize 字节，与记录偏移的差就是前缀长度；
            // 本地头偏移同样要加上这个前缀再定位。
            long actualCdStart = zip64RecordPosition >= 0 ? zip64RecordPosition - cdSize : eocdPosition - cdSize;
            if (actualCdStart > 0 && actualCdStart + 4 <= total
                    && ZipFormat.signature(source.read(actualCdStart, 4), 0) == ZipFormat.CENTRAL_HEADER) {
                if (actualCdStart != cdOffset) {
                    baseOffset = actualCdStart - cdOffset;
                    absolute = actualCdStart;
                }
            }
        }
        if (absolute == cdOffset && absolute + 4 <= total
                && ZipFormat.signature(source.read(absolute, 4), 0) != ZipFormat.CENTRAL_HEADER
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
            // CD 里时间是 16 位、日期是 16 位，合起来才是完整 DOS 时间戳
            int dosTime = ZipFormat.u16(header, 12) | (ZipFormat.u16(header, 14) << 16);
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

            ZipEntryMeta entry = new ZipEntryMeta(name, flags, method, crc, compressedSize, size, dosTime,
                    localOffset, aesStrength, aesMethod, diskNumber,
                    commentLength == 0 ? "" : decodeName(
                            source.read(position + 46 + nameLength + extraLength, commentLength), 0),
                    extra,
                    ZipFormat.u32(header, 38),
                    ZipFormat.u16(header, 4),
                    ZipFormat.u16(header, 36));
            int actualMethod = entry.actualMethod();
            if (actualMethod != ZipFormat.METHOD_STORE && actualMethod != ZipFormat.METHOD_DEFLATE) {
                // 与 JDK ZipFile 同口径：中央目录里的压缩方法只支持 store/deflate，未知方法在打开时拒绝
                throw new IOException("不支持的压缩方法 " + method + "：" + name);
            }
            result.add(entry);
            position += 46L + nameLength + extraLength + commentLength;
        }
        return result;
    }

    private long[] readZip64(long eocdPosition) throws IOException {
        if (eocdPosition < 20) {
            return null;
        }
        long locatorPosition = eocdPosition - 20;
        byte[] locator = source.read(locatorPosition, 20);
        if (ZipFormat.signature(locator, 0) != ZipFormat.ZIP64_LOCATOR) {
            return null;
        }
        long recordedOffset = ZipFormat.u64(locator, 8);
        long recordPosition = -1;
        if (recordedOffset >= 0 && recordedOffset + 56 <= source.size()
                && ZipFormat.signature(source.read(recordedOffset, 4), 0) == ZipFormat.ZIP64_END) {
            recordPosition = recordedOffset;
        }
        if (recordPosition < 0 && locatorPosition >= 56) {
            // 带前置数据的归档里记录偏移不含前缀：Zip64 记录就紧挨着 locator 之前
            long candidate = locatorPosition - 56;
            byte[] probe = source.read(candidate, 56);
            if (ZipFormat.signature(probe, 0) == ZipFormat.ZIP64_END
                    && ZipFormat.u64(probe, 4) == 44) {
                recordPosition = candidate;
            } else {
                long windowStart = Math.max(0, locatorPosition - 1_048_576L);
                int windowLength = (int) (locatorPosition - windowStart);
                byte[] window = source.read(windowStart, windowLength);
                for (int i = windowLength - 56; i >= 0; i--) {
                    if (ZipFormat.signature(window, i) == ZipFormat.ZIP64_END) {
                        long recordSize = ZipFormat.u64(window, i + 4);
                        if (recordSize >= 44 && 12 + recordSize == locatorPosition - (windowStart + i)) {
                            recordPosition = windowStart + i;
                            break;
                        }
                    }
                }
            }
        }
        if (recordPosition < 0) {
            return null;
        }
        byte[] record = source.read(recordPosition, 56);
        if (ZipFormat.signature(record, 0) != ZipFormat.ZIP64_END) {
            return null;
        }
        // {条目数, CD 大小, CD 偏移, CD 起始卷号, Zip64 EOCD 实际位置}
        return new long[]{ZipFormat.u64(record, 32), ZipFormat.u64(record, 40),
                ZipFormat.u64(record, 48), ZipFormat.u32(record, 20), recordPosition};
    }

    /**
     * 条目名解码：显式字符集优先；否则有 UTF-8 标志按 UTF-8，无标志先试 UTF-8，失败回退 ISO-8859-1。
     */
    private String decodeName(byte[] name, int flags) {
        if (charset != null) {
            return new String(name, charset);
        }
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
