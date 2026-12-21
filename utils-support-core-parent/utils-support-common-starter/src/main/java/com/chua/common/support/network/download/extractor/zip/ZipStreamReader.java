package com.chua.common.support.network.download.extractor.zip;

import javax.crypto.Mac;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Inflater;

/**
 * 零落盘顺序读 ZIP（对应 {@code java.util.zip.ZipInputStream}）。
 *
 * <p>直接从输入流按本地文件头逐条推进，不落临时文件：store/deflate、UTF-8 或指定字符集名
 * （{@link #ZipStreamReader(InputStream, java.nio.charset.Charset)}）、
 * ZipCrypto（含 data descriptor）、WinZip AES（需尺寸已知，因为认证码在数据尾部）、
 * 4/8 字节 data descriptor、本地 Zip64 extra 真实尺寸、读时 CRC 校验。
 * 干净流结束（空流、只有本地头没有中央目录的流）与 JDK {@code ZipInputStream} 一样返回 null；
 * STORE + 尺寸未知（descriptor）与 JDK 一样明确抛错（无法在字节流里无歧义地找描述符）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ZipStreamReader implements Closeable {

    private final PushbackInputStream in;
    private final String password;
    private final java.nio.charset.Charset charset;
    private final byte[] buffer = new byte[8192];

    private ZipEntryMeta current;
    private boolean currentDone = true;
    private Inflater inflater;
    private InputStream rawData;
    private long remainingData;
    private CRC32 crc;
    private boolean descriptor;
    private boolean encryptedDescriptor;
    private boolean zip64Descriptor;
    private long expectedCrc;
    private boolean expectedCrcKnown;
    private int method;
    private boolean reachedEnd;

    /**
     * 无密码读取。
     */
    public ZipStreamReader(InputStream source) {
        this(source, null, null);
    }

    /**
     * 带密码读取。
     */
    public ZipStreamReader(InputStream source, String password) {
        this(source, password, null);
    }

    /**
     * 指定条目名字符集（对应 JDK {@code ZipInputStream(InputStream, Charset)}）。
     */
    public ZipStreamReader(InputStream source, java.nio.charset.Charset charset) {
        this(source, null, charset);
    }

    /**
     * 带密码并指定条目名字符集；charset 为 null 时沿默认 UTF-8/回退策略。
     */
    public ZipStreamReader(InputStream source, String password, java.nio.charset.Charset charset) {
        this.in = new PushbackInputStream(new java.io.BufferedInputStream(source, buffer.length), buffer.length);
        this.password = password;
        this.charset = charset;
    }

    /**
     * 读取下一个条目（读到中央目录/结束时返回 {@code null}）。
     */
    public ZipEntryMeta nextEntry() throws IOException {
        if (reachedEnd) {
            return null;
        }
        if (current != null && !currentDone) {
            drainCurrent();
        }
        closeCurrent();
        while (true) {
            int signature;
            try {
                signature = readInt();
            } catch (EOFException endOfStream) {
                // 与 JDK ZipInputStream 同口径：流到条目边界即结束（只有本地头、没有中央目录的流也可读）
                reachedEnd = true;
                return null;
            }
            if (signature == ZipFormat.END_OF_CENTRAL) {
                int rest = ZipFormat.u16(readBytes(18), 16);
                if (rest > 0) {
                    readBytes(rest);
                }
                reachedEnd = true;
                return null;
            }
            if (signature == ZipFormat.CENTRAL_HEADER) {
                // 顺序读遇到中央目录即结束（整体结构与 JDK 一致）
                reachedEnd = true;
                return null;
            }
            if (signature == ZipFormat.ZIP64_END || signature == ZipFormat.ZIP64_LOCATOR) {
                reachedEnd = true;
                return null;
            }
            if (signature != ZipFormat.LOCAL_HEADER) {
                // 与 JDK ZipInputStream 同口径：非本地头签名（垃圾/尾随数据）视为流结束返回 null
                reachedEnd = true;
                return null;
            }
            ZipEntryMeta meta = readLocalEntry();
            if (meta.name().isEmpty()) {
                continue;
            }
            current = meta;
            currentDone = false;
            return meta;
        }
    }

    /**
     * 读取当前条目数据（解压后）。
     */
    public int read(byte[] target, int offset, int length) throws IOException {
        if (current == null || currentDone) {
            return -1;
        }
        if (length == 0) {
            return 0;
        }
        if (method == ZipFormat.METHOD_STORE) {
            if (descriptor) {
                throw new IOException("STORE + 尺寸未知（data descriptor）无法顺序解压：" + current.name());
            }
            if (remainingData <= 0) {
                finishEntry();
                return -1;
            }
            int want = (int) Math.min(length, remainingData);
            int read = rawData.read(target, offset, want);
            if (read < 0) {
                throw new EOFException("ZIP 条目数据提前结束：" + current.name());
            }
            remainingData -= read;
            crc.update(target, offset, read);
            if (remainingData <= 0) {
                finishEntry();
            }
            return read;
        }
        int read = inflate(target, offset, length);
        if (read < 0) {
            finishEntry();
            return -1;
        }
        return read;
    }

    private int inflate(byte[] target, int offset, int length) throws IOException {
        while (true) {
            if (inflater.finished()) {
                pushBackRemaining();
                return -1;
            }
            int produced = inflateOrThrow(target, offset, length);
            if (produced > 0) {
                crc.update(target, offset, produced);
                return produced;
            }
            if (inflater.finished()) {
                // 压缩流以 0 输出到达结束（空条目 / 恰好整块的收尾，如 Deflater 对空输入产出的
                // "03 00" 一次 inflate 即 finished）。若此时还去按 remainingData 求 want 会
                // 因无剩余压缩字节提前抛 EOF。
                pushBackRemaining();
                return -1;
            }
            if (inflater.needsDictionary()) {
                throw new IOException("ZIP 条目需要未提供的 zlib 字典：" + current.name());
            }
            if (inflater.needsInput()) {
                if (encryptedDescriptor) {
                    // ZipCrypto + data descriptor：描述符不加密。逐字节【原始】读取（描述符也会
                    // 作为原始字节被读到），解密单字节喂给 inflater 使其不越过压缩流边界；
                    // 若该字节是压缩流结束后未消费的描述符首字节（getRemaining()>0），
                    // pushBackRemaining 必须回推【原始】字节而非解密后的字节，否则描述符解析被破坏。
                    int raw = in.read();
                    if (raw < 0) {
                        // 没有更多压缩字节，但仍需冲刷
                        inflater.setInput(new byte[0]);
                        int flushed = inflateOrThrow(target, offset, length);
                        if (flushed > 0) {
                            crc.update(target, offset, flushed);
                            return flushed;
                        }
                        if (inflater.finished()) {
                            pushBackRemaining();
                            return -1;
                        }
                        throw new EOFException("ZIP 压缩数据提前结束：" + current.name());
                    }
                    lastRawByte = raw;
                    lastInputLength = 1;
                    buffer[0] = zipCrypto.decrypt((byte) raw);
                    inflater.setInput(buffer, 0, 1);
                } else {
                    int want = buffer.length;
                    if (!descriptor) {
                        want = (int) Math.min(want, remainingData);
                    }
                    if (want <= 0) {
                        throw new EOFException("ZIP 压缩数据提前结束：" + current.name());
                    }
                    int read = rawData.read(buffer, 0, want);
                    if (read < 0) {
                        if (descriptor) {
                            // 没有更多压缩字节，但仍需冲刷
                            inflater.setInput(new byte[0]);
                            int flushed = inflateOrThrow(target, offset, length);
                            if (flushed > 0) {
                                crc.update(target, offset, flushed);
                                return flushed;
                            }
                            if (inflater.finished()) {
                                pushBackRemaining();
                                return -1;
                            }
                        }
                        throw new EOFException("ZIP 压缩数据提前结束：" + current.name());
                    }
                    if (!descriptor) {
                        remainingData -= read;
                    }
                    if (read == 0) {
                        throw new EOFException("ZIP 压缩数据提前结束：" + current.name());
                    }
                    lastInputLength = read;
                    inflater.setInput(buffer, 0, read);
                }
            }
        }
    }

    private int inflateOrThrow(byte[] target, int offset, int length) throws IOException {
        try {
            return inflater.inflate(target, offset, length);
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException("ZIP 压缩数据非法：" + e.getMessage(), e);
        }
    }

    private void pushBackRemaining() throws IOException {
        int remaining = inflater.getRemaining();
        if (remaining > 0) {
            if (encryptedDescriptor && lastInputLength == 1) {
                // ZipCrypto + data descriptor：最后喂入的 1 字节是压缩流结束后未消费的
                // 描述符首字节。它经 decrypt 写进 buffer，回推必须用【原始】字节，
                // 否则 finishEntry 读描述符会读到解密后的乱码（CRC 假错 / 签名偏移）。
                in.unread(lastRawByte);
                return;
            }
            int start = inflaterRemainingStart(remaining);
            in.unread(buffer, start, remaining);
        }
    }

    /**
     * {@link Inflater#getRemaining()} 的字节位于最近一次 setInput 的缓冲尾部。
     */
    private int inflaterRemainingStart(int remaining) {
        // 由于我们每次都用 buffer 全量 setInput，剩余字节总是位于 buffer 的 [lastInputLength - remaining, lastInputLength)
        return lastInputLength - remaining;
    }

    private int lastInputLength;

    /**
     * ZipCrypto 条目当前的解密状态（仅在 {@code encryptedDescriptor} 模式下用于逐字节原始喂入）。
     */
    private ZipCrypto zipCrypto;

    /**
     * encryptedDescriptor 模式最近一次喂入的【原始】（未解密）字节，pushback 需要回推到原始流。
     */
    private int lastRawByte;

    private void drainCurrent() throws IOException {
        byte[] sink = new byte[8192];
        while (read(sink, 0, sink.length) > 0) {
            // 丢弃剩余数据
        }
    }

    private void closeCurrent() {
        if (inflater != null) {
            inflater.end();
            inflater = null;
        }
        rawData = null;
        zipCrypto = null;
        current = null;
        currentDone = true;
    }

    /**
     * 读完当前条目：校验 CRC、消费 data descriptor。
     */
    private void finishEntry() throws IOException {
        if (currentDone) {
            return;
        }
        long actualCrc = crc.getValue();
        if (descriptor) {
            int signature = readInt();
            long storedCrc;
            if (signature == ZipFormat.DATA_DESCRIPTOR) {
                storedCrc = readInt() & 0xFFFFFFFFL;
            } else {
                storedCrc = signature & 0xFFFFFFFFL;
            }
            if (zip64Descriptor) {
                readLong();
                readLong();
            } else {
                readInt();
                readInt();
            }
            expectedCrc = storedCrc;
            expectedCrcKnown = true;
        }
        if (expectedCrcKnown && expectedCrc != 0 && actualCrc != expectedCrc) {
            throw new IOException("ZIP 条目 CRC 校验失败：" + current.name()
                    + "（期望 " + Long.toHexString(expectedCrc)
                    + "，实际 " + Long.toHexString(actualCrc) + "）");
        }
        currentDone = true;
        closeCurrent();
    }

    private ZipEntryMeta readLocalEntry() throws IOException {
        byte[] header = readBytes(26);
        int flags = ZipFormat.u16(header, 2);
        int entryMethod = ZipFormat.u16(header, 4);
        int dosTime = ZipFormat.u16(header, 6) | (ZipFormat.u16(header, 8) << 16);
        long storedCrc = ZipFormat.u32(header, 10);
        long compressedSize = ZipFormat.u32(header, 14);
        long size = ZipFormat.u32(header, 18);
        int nameLength = ZipFormat.u16(header, 22);
        int extraLength = ZipFormat.u16(header, 24);
        byte[] nameBytes = readBytes(nameLength);
        byte[] extra = extraLength == 0 ? new byte[0] : readBytes(extraLength);
        String name = decodeName(nameBytes, flags);

        boolean hasDescriptor = (flags & ZipFormat.FLAG_DESCRIPTOR) != 0;
        int aesStrength = 0;
        int aesMethod = entryMethod;
        boolean zip64 = false;
        int position = 0;
        while (position + 4 <= extra.length) {
            int id = ZipFormat.u16(extra, position);
            int length = ZipFormat.u16(extra, position + 2);
            if (position + 4 + length > extra.length) {
                break;
            }
            if (id == ZipFormat.EXTRA_AES && length >= 7) {
                // AES extra 布局：id(2) size(2) version(2) vendor "AE"(2) strength(1) actualMethod(2)
                aesStrength = extra[position + 8] & 0xFF;
                aesMethod = ZipFormat.u16(extra, position + 9);
            } else if (id == ZipFormat.EXTRA_ZIP64) {
                zip64 = true;
                // 本地 Zip64 extra 只有「未压缩尺寸、压缩尺寸」两段，且仅对应头部为 0xFFFFFFFF 的字段
                int cursor = position + 4;
                int limit = cursor + length;
                if (size == 0xFFFFFFFFL && cursor + 8 <= limit) {
                    size = ZipFormat.u64(extra, cursor);
                    cursor += 8;
                }
                if (compressedSize == 0xFFFFFFFFL && cursor + 8 <= limit) {
                    compressedSize = ZipFormat.u64(extra, cursor);
                }
            }
            position += 4 + length;
        }

        method = entryMethod == ZipFormat.METHOD_AES ? aesMethod : entryMethod;
        crc = new CRC32();
        expectedCrc = storedCrc;
        expectedCrcKnown = storedCrc != 0 && !hasDescriptor;
        descriptor = hasDescriptor;
        encryptedDescriptor = hasDescriptor && (flags & ZipFormat.FLAG_ENCRYPTED) != 0;
        zip64Descriptor = zip64;
        remainingData = compressedSize;

        InputStream raw = in;
        if ((flags & ZipFormat.FLAG_ENCRYPTED) != 0) {
            if (password == null || password.isEmpty()) {
                throw new IOException("条目已加密，未提供密码：" + name);
            }
            if (entryMethod == ZipFormat.METHOD_AES) {
                if (hasDescriptor || compressedSize == 0) {
                    throw new IOException("AES + 尺寸未知（data descriptor）无法顺序解压：" + name);
                }
                raw = openAesStream(raw, aesStrength, compressedSize);
                remainingData = compressedSize - ZipAes.saltLength(aesStrength) - 2 - ZipAes.AUTH_LENGTH;
            } else {
                raw = openZipCryptoStream(raw, storedCrc, dosTime & 0xFFFF, hasDescriptor, name);
                remainingData = compressedSize - ZipCrypto.HEADER_SIZE;
            }
        }
        rawData = raw;
        lastInputLength = 0;
        if (method == ZipFormat.METHOD_DEFLATE) {
            inflater = new Inflater(true);
        } else if (method != ZipFormat.METHOD_STORE) {
            throw new IOException("不支持的压缩方法 " + method + "：" + name);
        }
        return new ZipEntryMeta(name, flags, entryMethod, storedCrc, compressedSize, size, dosTime,
                0, aesStrength, aesMethod, 0, "", extra, 0, 20, 0);
    }

    private InputStream openZipCryptoStream(InputStream raw, long expectedCrc, int dosTime,
                                            boolean hasDescriptor, String name) throws IOException {
        byte[] header = readBytes(raw, ZipCrypto.HEADER_SIZE);
        ZipCrypto crypto = new ZipCrypto(ZipCrypto.passwordBytes(password.toCharArray()));
        byte last = 0;
        for (int i = 0; i < header.length; i++) {
            last = crypto.decrypt(header[i]);
        }
        byte byCrc = (byte) (expectedCrc >>> 24);
        byte byTime = (byte) ((dosTime & 0xFFFF) >>> 8);
        if (last != byCrc && last != byTime) {
            throw new IOException("ZIP 密码错误或归档已损坏：" + name);
        }
        this.zipCrypto = crypto;
        return new InputStream() {
            @Override
            public int read() throws IOException {
                int value = raw.read();
                return value < 0 ? -1 : (crypto.decrypt((byte) value) & 0xFF);
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = raw.read(buffer, offset, length);
                for (int i = 0; i < read; i++) {
                    buffer[offset + i] = crypto.decrypt(buffer[offset + i]);
                }
                return read;
            }
        };
    }

    private InputStream openAesStream(InputStream raw, int strength, long compressedSize) throws IOException {
        int saltLength = ZipAes.saltLength(strength);
        int keyLength = ZipAes.keyLength(strength);
        byte[] salt = readBytes(raw, saltLength);
        byte[] verifier = readBytes(raw, ZipAes.VERIFIER_LENGTH);
        byte[] material;
        ZipAes.AesCtr ctr;
        Mac mac;
        try {
            material = ZipAes.keyMaterial(password.toCharArray(), salt, keyLength);
            if (!Arrays.equals(ZipAes.verifier(material, keyLength), verifier)) {
                throw new IOException("ZIP 密码错误：" + currentNamePlaceholder());
            }
            ctr = new ZipAes.AesCtr(ZipAes.encryptionKey(material, keyLength));
            mac = ZipAes.hmac(ZipAes.macKey(material, keyLength));
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("AES 初始化失败：" + e.getMessage(), e);
        }
        long cipherLength = compressedSize - saltLength - ZipAes.VERIFIER_LENGTH - ZipAes.AUTH_LENGTH;
        InputStream limited = new InputStream() {
            private long remaining = cipherLength;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int read = read(one, 0, 1);
                return read <= 0 ? -1 : (one[0] & 0xFF);
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                if (remaining <= 0) {
                    verifyAuth();
                    return -1;
                }
                int want = (int) Math.min(length, remaining);
                int read = raw.read(buffer, offset, want);
                if (read < 0) {
                    throw new EOFException("AES 条目数据提前结束");
                }
                mac.update(buffer, offset, read);
                try {
                    ctr.xor(buffer, offset, read);
                } catch (java.security.GeneralSecurityException e) {
                    throw new IOException("AES 解密失败：" + e.getMessage(), e);
                }
                remaining -= read;
                if (remaining <= 0) {
                    verifyAuth();
                }
                return read;
            }

            private boolean verified;

            private void verifyAuth() throws IOException {
                if (verified) {
                    return;
                }
                verified = true;
                byte[] actual = readBytes(raw, ZipAes.AUTH_LENGTH);
                byte[] expected = Arrays.copyOfRange(mac.doFinal(), 0, ZipAes.AUTH_LENGTH);
                if (!Arrays.equals(actual, expected)) {
                    throw new IOException("ZIP AES 认证失败（密码错误或数据被篡改）");
                }
            }
        };
        return limited;
    }

    private String currentNamePlaceholder() {
        return current != null ? current.name() : "<entry>";
    }

    private byte[] readBytes(int length) throws IOException {
        return readBytes(in, length);
    }

    private static byte[] readBytes(InputStream source, int length) throws IOException {
        byte[] data = new byte[length];
        int read = 0;
        while (read < length) {
            int current = source.read(data, read, length - read);
            if (current < 0) {
                throw new EOFException("ZIP 数据提前结束（期望 " + length + " 字节，实际 " + read + "）");
            }
            read += current;
        }
        return data;
    }

    private int readInt() throws IOException {
        byte[] data = readBytes(4);
        return (int) ZipFormat.u32(data, 0);
    }

    private long readLong() throws IOException {
        return ZipFormat.u64(readBytes(8), 0);
    }

    private String decodeName(byte[] name, int flags) {
        if (charset != null) {
            return new String(name, charset);
        }
        if ((flags & ZipFormat.FLAG_UTF8) != 0) {
            return decodeUtf8(name);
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

    private static String decodeUtf8(byte[] name) {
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
        closeCurrent();
        in.close();
    }
}
