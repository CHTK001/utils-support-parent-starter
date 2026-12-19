package com.chua.common.support.network.download.extractor.zip;

import javax.crypto.Mac;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/**
 * 自研 ZIP 写入器（纯 JDK，覆盖 JDK {@code ZipOutputStream} 的能力）。
 *
 * <p>两种用法：{@code new ZipWriter(File)}（支持分卷、首块分卷标记）与
 * {@code new ZipWriter(OutputStream)}（顺序写到任意流，与 JDK 同形态），均可指定条目名/注释字符集
 * （非 UTF-8 时不置 EFS，对应 JDK {@code ZipOutputStream(OutputStream, Charset)}）。
 * 支持 store/deflate（等级 0–9）与**按条目混用**（{@link EntryOptions#method()}）、
 * ZipCrypto / WinZip AES-128/192/256 密码、**Zip64**（大尺寸/大偏移/条目数 > 65535）、
 * 条目注释、DOS 时间、自定义 extra、外部属性、归档注释；非 AES 的 DEFLATE 条目用 data descriptor 流式写，
 * STORE 与 AES 条目把 CRC/尺寸预写进本地头（JDK {@code ZipInputStream} 拒绝 STORE+descriptor；
 * AES 认证码在尾部、顺序读端必须先知道压缩尺寸，AES+DEFLATE 因此先预压缩到临时文件拿尺寸），不缓存整包。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class ZipWriter implements Closeable {

    /**
     * 加密方式。
     */
    public enum Encryption {
        /** 不加密 */
        NONE,
        /** 传统 ZipCrypto */
        ZIP_CRYPTO,
        /** WinZip AES-128（AE-1） */
        AES128,
        /** WinZip AES-192（AE-3） */
        AES192,
        /** WinZip AES-256（AE-2） */
        AES256;

        /**
         * 是否 WinZip AES 系列。
         */
        boolean isAes() {
            return this == AES128 || this == AES192 || this == AES256;
        }

        /**
         * WinZip AES 强度标记（对应 0x9901 extra 的 strength 字节）。
         */
        int aesStrength() {
            return this == AES128 ? ZipAes.AE_1 : this == AES192 ? ZipAes.AE_3 : ZipAes.AE_2;
        }
    }

    /**
     * 单条目附加选项（与 {@code ZipEntry} 的 comment/time/extra/attributes/method 对应）。
     *
     * @param comment            条目注释
     * @param dosTime            DOS 时间（null 用当前时间）
     * @param extra              自定义 extra field 原始字节
     * @param externalAttributes 外部属性（Unix 权限 / DOS 属性）
     * @param method             压缩方法（null = 按全局 level 推导：level=0 为 STORE，否则 DEFLATE）；
     *                           支持按条目混用 {@link ZipFormat#METHOD_STORE}/{@link ZipFormat#METHOD_DEFLATE}
     */
    public record EntryOptions(String comment, Integer dosTime, byte[] extra, long externalAttributes,
                               Integer method) {

        /**
         * 防御性拷贝与压缩方法校验。
         */
        public EntryOptions {
            extra = extra == null ? new byte[0] : extra.clone();
            if (method != null && method != ZipFormat.METHOD_STORE && method != ZipFormat.METHOD_DEFLATE) {
                throw new IllegalArgumentException("不支持的压缩方法（仅 0/8）：" + method);
            }
        }

        /**
         * 兼容四参构造（方法按全局 level 推导）。
         */
        public EntryOptions(String comment, Integer dosTime, byte[] extra, long externalAttributes) {
            this(comment, dosTime, extra, externalAttributes, null);
        }

        @Override
        public byte[] extra() {
            return extra.clone();
        }

        /**
         * 默认值（无注释、当前时间、无额外字段、无属性、方法随全局 level）。
         */
        public static EntryOptions defaults() {
            return new EntryOptions(null, null, new byte[0], 0, null);
        }
    }

    private static final long MAX32 = 0xFFFFFFFFL;

    private final File target;
    private final OutputStream stream;
    private final java.nio.charset.Charset charset;
    private long splitSize;
    private int level = Deflater.DEFAULT_COMPRESSION;
    private Encryption encryption = Encryption.NONE;
    private char[] password;
    private boolean forceZip64;
    private String archiveComment = "";
    private final List<CentralRecord> central = new ArrayList<>();
    private Sink sink;
    private boolean finished;

    /**
     * 写到文件（可分卷，UTF-8 条目名/注释）。
     */
    public ZipWriter(File target) {
        this(target, null);
    }

    /**
     * 写到文件（可分卷，指定条目名/注释字符集，对应 JDK {@code ZipOutputStream(OutputStream, Charset)}）。
     */
    public ZipWriter(File target, java.nio.charset.Charset charset) {
        this.target = target.getAbsoluteFile();
        this.stream = null;
        this.charset = charset == null ? StandardCharsets.UTF_8 : charset;
    }

    /**
     * 写到任意输出流（顺序写，不支持分卷；close 会关闭该流，与 JDK 一致；UTF-8 文件名/注释）。
     */
    public ZipWriter(OutputStream stream) {
        this(stream, null);
    }

    /**
     * 写到任意输出流（指定条目名/注释字符集；非 UTF-8 时不置 UTF-8 标志位，与 JDK 同口径）。
     */
    public ZipWriter(OutputStream stream, java.nio.charset.Charset charset) {
        if (stream == null) {
            throw new IllegalArgumentException("输出流不能为空");
        }
        this.stream = stream;
        this.target = null;
        this.charset = charset == null ? StandardCharsets.UTF_8 : charset;
    }

    /**
     * 按选项/全局 level 解析该条目实际压缩方法（Per-entry method 优先，支持 STORE/DEFLATE 混写）。
     */
    private int resolveMethod(EntryOptions options) {
        if (options != null && options.method() != null) {
            return options.method();
        }
        return level == Deflater.NO_COMPRESSION ? ZipFormat.METHOD_STORE : ZipFormat.METHOD_DEFLATE;
    }

    private byte[] encode(String value) {
        return value == null ? new byte[0] : value.getBytes(charset);
    }

    /**
     * 与 JDK 同口径：只有 UTF-8 才置 EFS（0x0800）标志位，其它字符集按原字节写且不置位。
     */
    private int nameFlags() {
        return StandardCharsets.UTF_8.equals(charset) ? ZipFormat.FLAG_UTF8 : 0;
    }

    /**
     * 压缩等级 0–9（0 = 仅存储；{@link Deflater#DEFAULT_COMPRESSION} = 默认）。
     */
    public ZipWriter level(int level) {
        if (level < Deflater.DEFAULT_COMPRESSION || level > Deflater.BEST_COMPRESSION) {
            throw new IllegalArgumentException("压缩等级必须是 -1 或 0..9：" + level);
        }
        ensureConfigurable();
        this.level = level;
        return this;
    }

    /**
     * 密码与加密方式。
     */
    public ZipWriter password(String password, Encryption type) {
        ensureConfigurable();
        if (type != Encryption.NONE && (password == null || password.isEmpty())) {
            throw new IllegalArgumentException("加密方式 " + type + " 需要密码");
        }
        this.encryption = type == null ? Encryption.NONE : type;
        this.password = password == null ? null : password.toCharArray();
        return this;
    }

    /**
     * 分卷大小（字节，0 = 不分卷，最小 64KB）；写到输出流时不可用。
     */
    public ZipWriter splitSize(long splitSize) {
        ensureConfigurable();
        if (stream != null && splitSize != 0) {
            throw new IllegalStateException("写到输出流时不能分卷");
        }
        if (splitSize != 0 && splitSize < 65536L) {
            throw new IllegalArgumentException("分卷大小不得小于 65536 字节（64KB）：" + splitSize);
        }
        this.splitSize = splitSize;
        return this;
    }

    /**
     * 强制 Zip64（条目 extra + 8 字节描述符 + EOCD64）；默认按需启用。
     */
    public ZipWriter zip64(boolean force) {
        ensureConfigurable();
        this.forceZip64 = force;
        return this;
    }

    /**
     * 归档注释（写入 EOCD，与 JDK {@code ZipOutputStream#setComment} 同口径，UTF-8，最长 65535 字节）。
     */
    public ZipWriter comment(String comment) {
        ensureConfigurable();
        String value = comment == null ? "" : comment;
        int length = encode(value).length;
        if (length > 0xFFFF) {
            throw new IllegalArgumentException("ZIP 归档注释超长：" + length + " 字节（上限 65535）");
        }
        this.archiveComment = value;
        return this;
    }

    private void ensureConfigurable() {
        if (sink != null) {
            throw new IllegalStateException("已经写入条目，不能再改压缩等级/密码/分卷设置");
        }
    }

    /**
     * 加入文件（条目名取文件名）。
     */
    public ZipWriter add(File source) throws IOException {
        return add(source, source.getName());
    }

    /**
     * 加入文件（自定义条目名）。
     */
    public ZipWriter add(File source, String entryName) throws IOException {
        return add(source, entryName, EntryOptions.defaults());
    }

    /**
     * 加入文件（带注释/时间/extra/属性）。
     */
    public ZipWriter add(File source, String entryName, EntryOptions options) throws IOException {
        if (source == null || !source.isFile()) {
            throw new IOException("源文件不存在：" + source);
        }
        long knownCrc = resolveMethod(options) == ZipFormat.METHOD_STORE ? crcOf(source) : 0L;
        try (InputStream input = new FileInputStream(source)) {
            return writeEntry(input, entryName, source.length(), options, knownCrc);
        }
    }

    /**
     * 加入内存数据。
     */
    public ZipWriter add(byte[] data, String entryName) throws IOException {
        return add(data, entryName, EntryOptions.defaults());
    }

    /**
     * 加入内存数据（带选项）。
     */
    public ZipWriter add(byte[] data, String entryName, EntryOptions options) throws IOException {
        long knownCrc = resolveMethod(options) == ZipFormat.METHOD_STORE ? crcOf(data) : 0L;
        try (InputStream input = new java.io.ByteArrayInputStream(data)) {
            return writeEntry(input, entryName, data.length, options, knownCrc);
        }
    }

    /**
     * 加入目录条目。
     */
    public ZipWriter addDirectory(String entryName) throws IOException {
        return addDirectory(entryName, EntryOptions.defaults());
    }

    /**
     * 加入目录条目（带选项）。
     */
    public ZipWriter addDirectory(String entryName, EntryOptions options) throws IOException {
        String name = entryName.endsWith("/") ? entryName : entryName + "/";
        ensureSink();
        long localOffset = sink.position();
        byte[] nameBytes = encode(name);
        int flags = nameFlags();
        int dosTime = options.dosTime() != null ? options.dosTime() : ZipFormat.nowDosDateTime();
        writeLocalHeader(flags, ZipFormat.METHOD_STORE, dosTime, nameBytes, options.extra(),
                false, 0L, 0L, 0L);
        // 目录条目没有数据也没有 data descriptor（标志位里没置 0x08，写了描述符会让顺序读把它们当条目头）
        central.add(new CentralRecord(nameBytes, new byte[0], options, flags, ZipFormat.METHOD_STORE, dosTime,
                0, 0, 0, localOffset, false));
        return this;
    }

    private ZipWriter writeEntry(InputStream input, String entryName, long declaredSize,
                                 EntryOptions options, long knownCrc) throws IOException {
        ensureSink();
        long localOffset = sink.position();
        byte[] nameBytes = encode(entryName);
        boolean store = resolveMethod(options) == ZipFormat.METHOD_STORE;
        boolean aes = encryption.isAes();
        // AES 的认证码在数据尾部，顺序读端必须先知道压缩后长度（本地头写实际尺寸），
        // 因此 AES + DEFLATE 先预压缩到临时文件拿尺寸/CRC，再写本地头。
        boolean precompressed = !store && aes;
        int actualMethod = store ? ZipFormat.METHOD_STORE : ZipFormat.METHOD_DEFLATE;
        int methodField = aes ? ZipFormat.METHOD_AES : actualMethod;
        int flags = nameFlags() | ((store || precompressed) ? 0 : ZipFormat.FLAG_DESCRIPTOR);
        if (encryption != Encryption.NONE) {
            flags |= ZipFormat.FLAG_ENCRYPTED;
        }
        int dosTime = options.dosTime() != null ? options.dosTime() : ZipFormat.nowDosDateTime();
        boolean zip64Entry = forceZip64 || declaredSize >= MAX32 || localOffset >= MAX32
                || zip64Archive();
        byte[] aesExtra = aes ? aesExtra(actualMethod, encryption.aesStrength()) : new byte[0];
        byte[] extra = concat(aesExtra, options.extra());

        File spoolFile = null;
        try {
            long spoolSize = 0;
            long spoolCrc = 0;
            long spoolCompressed = 0;
            if (precompressed) {
                spoolFile = java.nio.file.Files.createTempFile("chua-zip-aes-", ".tmp").toFile();
                CRC32 pre = new CRC32();
                Deflater deflater = new Deflater(level, true);
                try (OutputStream fileOut = new BufferedOutputStream(new FileOutputStream(spoolFile), 8192);
                     DeflaterOutputStream defOut = new DeflaterOutputStream(fileOut, deflater, 8192)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) > 0) {
                        pre.update(buffer, 0, read);
                        spoolSize += read;
                        defOut.write(buffer, 0, read);
                    }
                    defOut.finish();
                    defOut.flush();
                } finally {
                    deflater.end();
                }
                spoolCrc = pre.getValue();
                spoolCompressed = spoolFile.length();
            }
            long headerCrc = 0;
            long headerCompressed = 0;
            long headerSize = 0;
            if (store) {
                headerCrc = knownCrc;
                headerSize = declaredSize;
                headerCompressed = declaredSize + encryptionOverhead();
            } else if (precompressed) {
                headerCrc = spoolCrc;
                headerSize = spoolSize;
                headerCompressed = spoolCompressed + encryptionOverhead();
            }
            byte[] zip64Extra = (store || precompressed)
                    ? (zip64Entry ? localZip64ExtraKnown(headerSize, headerCompressed) : new byte[0])
                    : (zip64Entry ? localZip64Extra() : new byte[0]);
            extra = concat(extra, zip64Extra);

            writeLocalHeader(flags, methodField, dosTime, nameBytes, extra, zip64Entry,
                    store || precompressed ? headerCrc : 0L,
                    store || precompressed ? headerCompressed : 0L,
                    store || precompressed ? headerSize : 0L);

            CRC32 crc = new CRC32();
            long size = 0;
            EntrySink entrySink = new EntrySink(sink, encryption, password, dosTime);
            try {
                if (store) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) > 0) {
                        crc.update(buffer, 0, read);
                        size += read;
                        entrySink.write(buffer, 0, read);
                    }
                } else if (precompressed) {
                    try (java.io.InputStream compressedInput = new java.io.BufferedInputStream(
                            new FileInputStream(spoolFile), 8192)) {
                        byte[] buffer = new byte[8192];
                        int read;
                        while ((read = compressedInput.read(buffer)) > 0) {
                            entrySink.write(buffer, 0, read);
                        }
                    }
                } else {
                    Deflater deflater = new Deflater(level, true);
                    DeflaterOutputStream compressed = new DeflaterOutputStream(entrySink, deflater, 8192);
                    try {
                        byte[] buffer = new byte[8192];
                        int read;
                        while ((read = input.read(buffer)) > 0) {
                            crc.update(buffer, 0, read);
                            size += read;
                            compressed.write(buffer, 0, read);
                        }
                        compressed.finish();
                        compressed.flush();
                    } finally {
                        deflater.end();
                    }
                }
            } finally {
                entrySink.close();
            }
            long compressedSize = entrySink.count();
            long crcValue = precompressed ? spoolCrc : crc.getValue();
            long uncompressedSize = precompressed ? spoolSize : size;
            boolean zip64Now = zip64Entry || compressedSize >= MAX32 || uncompressedSize >= MAX32;
            if (zip64Now && !zip64Entry) {
                throw new IOException("条目实际尺寸超过 4GB，但本地头未按 Zip64 写入（请用 zip64(true)）");
            }
            if (store) {
                if (size != declaredSize || compressedSize != headerCompressed || crc.getValue() != knownCrc) {
                    throw new IOException("STORE 条目实际数据与预计算的头不一致：" + entryName);
                }
            } else if (precompressed) {
                if (compressedSize != headerCompressed || uncompressedSize != headerSize) {
                    throw new IOException("AES 条目压缩尺寸与本地头预计算不一致：" + entryName);
                }
            } else {
                writeDataDescriptor(crcValue, compressedSize, uncompressedSize, zip64Now);
            }
            central.add(new CentralRecord(nameBytes, aesExtra, options, flags, methodField, dosTime,
                    crcValue, compressedSize, uncompressedSize, localOffset, zip64Now));
            return this;
        } finally {
            if (spoolFile != null) {
                spoolFile.delete();
            }
        }
    }

    private void ensureSink() throws IOException {
        if (finished) {
            throw new IOException("归档已结束，不能再写入条目");
        }
        if (sink == null) {
            sink = stream != null ? new StreamSink(stream) : new FileSink(target, splitSize);
        }
    }

    private boolean zip64Archive() {
        return central.size() >= 0xFFFF || (sink != null && sink.position() >= MAX32);
    }

    private void writeLocalHeader(int flags, int method, int dosTime, byte[] name, byte[] extra,
                                  boolean zip64, long crc, long compressedSize, long size) throws IOException {
        byte[] header = new byte[30];
        ZipFormat.putU32(header, 0, ZipFormat.LOCAL_HEADER);
        ZipFormat.putU16(header, 4, zip64 ? 45 : 20);
        ZipFormat.putU16(header, 6, flags);
        ZipFormat.putU16(header, 8, method);
        ZipFormat.putU16(header, 10, dosTime & 0xFFFF);
        ZipFormat.putU16(header, 12, (dosTime >>> 16) & 0xFFFF);
        ZipFormat.putU32(header, 14, crc);
        ZipFormat.putU32(header, 18, zip64 ? MAX32 : compressedSize);
        ZipFormat.putU32(header, 22, zip64 ? MAX32 : size);
        ZipFormat.putU16(header, 26, name.length);
        ZipFormat.putU16(header, 28, extra.length);
        sink.write(header, 0, header.length);
        sink.write(name, 0, name.length);
        if (extra.length > 0) {
            sink.write(extra, 0, extra.length);
        }
    }

    private void writeDataDescriptor(long crc, long compressedSize, long size, boolean zip64) throws IOException {
        int length = zip64 ? 24 : 16;
        byte[] descriptor = new byte[length];
        ZipFormat.putU32(descriptor, 0, ZipFormat.DATA_DESCRIPTOR);
        ZipFormat.putU32(descriptor, 4, crc);
        if (zip64) {
            ZipFormat.putU64(descriptor, 8, compressedSize);
            ZipFormat.putU64(descriptor, 16, size);
        } else {
            ZipFormat.putU32(descriptor, 8, compressedSize);
            ZipFormat.putU32(descriptor, 12, size);
        }
        sink.write(descriptor, 0, descriptor.length);
    }

    private static byte[] aesExtra(int actualMethod, int strength) {
        byte[] extra = new byte[11];
        ZipFormat.putU16(extra, 0, ZipFormat.EXTRA_AES);
        ZipFormat.putU16(extra, 2, 7);
        ZipFormat.putU16(extra, 4, 2);
        extra[6] = 'A';
        extra[7] = 'E';
        extra[8] = (byte) strength;
        ZipFormat.putU16(extra, 9, actualMethod);
        return extra;
    }

    /**
     * 本地头的 Zip64 extra：占位两个 8 字节尺寸（真实值在 8 字节 data descriptor 里）。
     */
    private static byte[] localZip64Extra() {
        byte[] extra = new byte[20];
        ZipFormat.putU16(extra, 0, ZipFormat.EXTRA_ZIP64);
        ZipFormat.putU16(extra, 2, 16);
        return extra;
    }

    /**
     * 已知尺寸的本地 Zip64 extra（STORE 条目没有 data descriptor，顺序读端只能从这里拿真实尺寸）。
     */
    private static byte[] localZip64ExtraKnown(long size, long compressedSize) {
        byte[] extra = new byte[20];
        ZipFormat.putU16(extra, 0, ZipFormat.EXTRA_ZIP64);
        ZipFormat.putU16(extra, 2, 16);
        ZipFormat.putU64(extra, 4, size);
        ZipFormat.putU64(extra, 12, compressedSize);
        return extra;
    }

    /**
     * 加密头/尾给压缩后长度带来的固定开销（STORE 条目头部预写尺寸时需要算进去）。
     */
    private long encryptionOverhead() {
        if (encryption == Encryption.ZIP_CRYPTO) {
            return ZipCrypto.HEADER_SIZE;
        }
        if (encryption.isAes()) {
            return ZipAes.saltLength(encryption.aesStrength()) + ZipAes.VERIFIER_LENGTH + ZipAes.AUTH_LENGTH;
        }
        return 0L;
    }

    private static long crcOf(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    private static long crcOf(File file) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[8192];
        try (InputStream input = new FileInputStream(file)) {
            int read;
            while ((read = input.read(buffer)) > 0) {
                crc.update(buffer, 0, read);
            }
        }
        return crc.getValue();
    }

    /**
     * 中央目录用的 Zip64 extra：固定三段（未压缩、压缩、偏移），与三个 0xFFFFFFFF 字段一一对应。
     */
    private static byte[] zip64ExtraAll(long size, long compressedSize, long offset) {
        byte[] extra = new byte[28];
        ZipFormat.putU16(extra, 0, ZipFormat.EXTRA_ZIP64);
        ZipFormat.putU16(extra, 2, 24);
        ZipFormat.putU64(extra, 4, size);
        ZipFormat.putU64(extra, 12, compressedSize);
        ZipFormat.putU64(extra, 20, offset);
        return extra;
    }

    /**
     * Zip64 extra：按「未压缩、压缩、偏移」三段的顺序，只写需要的那几段。
     */
    private static byte[] zip64Extra(long size, long compressedSize, long offset, boolean includeOffset) {
        int count = (size >= MAX32 ? 1 : 0) + (compressedSize >= MAX32 ? 1 : 0) + (includeOffset ? 1 : 0);
        byte[] extra = new byte[4 + count * 8];
        ZipFormat.putU16(extra, 0, ZipFormat.EXTRA_ZIP64);
        ZipFormat.putU16(extra, 2, count * 8);
        int position = 4;
        if (size >= MAX32) {
            ZipFormat.putU64(extra, position, size);
            position += 8;
        }
        if (compressedSize >= MAX32) {
            ZipFormat.putU64(extra, position, compressedSize);
            position += 8;
        }
        if (includeOffset) {
            ZipFormat.putU64(extra, position, offset);
        }
        return extra;
    }

    private static byte[] concat(byte[] first, byte[] second) {
        if (first.length == 0) {
            return second;
        }
        if (second.length == 0) {
            return first;
        }
        byte[] result = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }

    /**
     * 结束归档：写中央目录与 EOCD（必要时 Zip64）；文件模式把最后一块改名为 .zip。
     */
    public void finish() throws IOException {
        if (finished) {
            return;
        }
        ensureSink();
        long cdOffset = sink.position();
        for (CentralRecord record : central) {
            byte[] zip64Extra = new byte[0];
            long sizeField = record.size();
            long compressedField = record.compressedSize();
            long offsetField = record.localOffset();
            if (record.zip64()) {
                // CD 里三个字段都被置成 0xFFFFFFFF，extra 必须按同样顺序带全三个 8 字节值
                zip64Extra = zip64ExtraAll(record.size(), record.compressedSize(), record.localOffset());
                sizeField = MAX32;
                compressedField = MAX32;
                offsetField = MAX32;
            }
            byte[] comment = record.options().comment() == null
                    ? new byte[0]
                    : encode(record.options().comment());
            byte[] extra = concat(concat(record.aesExtra(), record.options().extra()), zip64Extra);
            byte[] header = new byte[46];
            ZipFormat.putU32(header, 0, ZipFormat.CENTRAL_HEADER);
            ZipFormat.putU16(header, 4, 0x033F);
            ZipFormat.putU16(header, 6, record.zip64() ? 45 : 20);
            ZipFormat.putU16(header, 8, record.flags());
            ZipFormat.putU16(header, 10, record.method());
            ZipFormat.putU16(header, 12, record.dosTime() & 0xFFFF);
            ZipFormat.putU16(header, 14, (record.dosTime() >>> 16) & 0xFFFF);
            ZipFormat.putU32(header, 16, record.crc());
            ZipFormat.putU32(header, 20, compressedField);
            ZipFormat.putU32(header, 24, sizeField);
            ZipFormat.putU16(header, 28, record.name().length);
            ZipFormat.putU16(header, 30, extra.length);
            ZipFormat.putU16(header, 32, comment.length);
            int disk = sink.diskOf(record.localOffset());
            ZipFormat.putU16(header, 34, disk);
            ZipFormat.putU16(header, 36, 0);
            ZipFormat.putU32(header, 38, record.options().externalAttributes());
            ZipFormat.putU32(header, 42, record.zip64() ? MAX32 : record.localOffset() - sink.diskStart(disk));
            sink.write(header, 0, header.length);
            sink.write(record.name(), 0, record.name().length);
            if (extra.length > 0) {
                sink.write(extra, 0, extra.length);
            }
            if (comment.length > 0) {
                sink.write(comment, 0, comment.length);
            }
        }
        long cdSize = sink.position() - cdOffset;
        int diskOfCd = sink.diskOf(cdOffset);
        long cdRelative = cdOffset - sink.diskStart(diskOfCd);
        boolean zip64End = forceZip64 || central.size() >= 0xFFFF
                || cdOffset >= MAX32 || cdSize >= MAX32;
        if (zip64End) {
            writeZip64End(central.size(), cdSize, cdRelative, diskOfCd);
        }
        byte[] commentBytes = archiveComment == null || archiveComment.isEmpty()
                ? new byte[0]
                : encode(archiveComment);
        byte[] eocd = new byte[22 + commentBytes.length];
        ZipFormat.putU32(eocd, 0, ZipFormat.END_OF_CENTRAL);
        ZipFormat.putU16(eocd, 4, diskOfCd);
        ZipFormat.putU16(eocd, 6, diskOfCd);
        ZipFormat.putU16(eocd, 8, zip64End ? 0xFFFF : central.size());
        ZipFormat.putU16(eocd, 10, zip64End ? 0xFFFF : central.size());
        ZipFormat.putU32(eocd, 12, zip64End ? MAX32 : cdSize);
        ZipFormat.putU32(eocd, 16, zip64End ? MAX32 : cdRelative);
        ZipFormat.putU16(eocd, 20, commentBytes.length);
        if (commentBytes.length > 0) {
            System.arraycopy(commentBytes, 0, eocd, 22, commentBytes.length);
        }
        sink.write(eocd, 0, eocd.length);
        sink.finish();
        finished = true;
    }

    private void writeZip64End(int entries, long cdSize, long cdOffset, int cdDisk) throws IOException {
        long zip64Offset = sink.position();
        byte[] record = new byte[56];
        ZipFormat.putU32(record, 0, ZipFormat.ZIP64_END);
        ZipFormat.putU64(record, 4, 44);
        ZipFormat.putU16(record, 12, 45);
        ZipFormat.putU16(record, 14, 45);
        ZipFormat.putU32(record, 16, cdDisk);
        ZipFormat.putU32(record, 20, cdDisk);
        ZipFormat.putU64(record, 24, entries);
        ZipFormat.putU64(record, 32, entries);
        ZipFormat.putU64(record, 40, cdSize);
        ZipFormat.putU64(record, 48, cdOffset);
        sink.write(record, 0, record.length);

        byte[] locator = new byte[20];
        ZipFormat.putU32(locator, 0, ZipFormat.ZIP64_LOCATOR);
        ZipFormat.putU32(locator, 4, cdDisk);
        ZipFormat.putU64(locator, 8, zip64Offset);
        ZipFormat.putU32(locator, 16, 1);
        sink.write(locator, 0, locator.length);
    }

    @Override
    public void close() throws IOException {
        finish();
        if (sink != null) {
            sink.close();
        }
    }

    private record CentralRecord(byte[] name, byte[] aesExtra, EntryOptions options, int flags, int method,
                                 int dosTime, long crc, long compressedSize, long size,
                                 long localOffset, boolean zip64) {
    }

    /**
     * 输出目标：文件（可分卷）或任意流。
     */
    private interface Sink {
        void write(byte[] buffer, int offset, int length) throws IOException;

        long position();

        int diskOf(long position);

        long diskStart(int disk);

        void finish() throws IOException;

        void close() throws IOException;
    }

    /**
     * 流模式：直接顺序写，单卷。
     */
    private static final class StreamSink implements Sink {
        private final OutputStream out;
        private long total;

        StreamSink(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            out.write(buffer, offset, length);
            total += length;
        }

        @Override
        public long position() {
            return total;
        }

        @Override
        public int diskOf(long position) {
            return 0;
        }

        @Override
        public long diskStart(int disk) {
            return 0;
        }

        @Override
        public void finish() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    /**
     * 文件模式：按 splitSize 切成 {@code pkg.z01..zNN + pkg.zip}，首块写 4 字节分卷标记。
     */
    private static final class FileSink implements Sink {
        private final File target;
        private final long splitSize;
        private final File directory;
        private final String base;
        private final List<Long> partStarts = new ArrayList<>();
        private OutputStream current;
        private File currentFile;
        private int part = 1;
        private long partWritten;
        private long total;
        private boolean finished;

        FileSink(File target, long splitSize) throws IOException {
            this.target = target;
            this.splitSize = splitSize;
            this.directory = target.getParentFile();
            String name = target.getName();
            this.base = name.toLowerCase().endsWith(".zip") ? name.substring(0, name.length() - 4) : name;
            openPart();
            if (splitSize > 0) {
                byte[] marker = new byte[4];
                ZipFormat.putU32(marker, 0, ZipFormat.DATA_DESCRIPTOR);
                current.write(marker, 0, marker.length);
                partWritten += 4;
                total += 4;
            }
        }

        private void openPart() throws IOException {
            partStarts.add(total);
            if (splitSize <= 0) {
                currentFile = target;
            } else {
                currentFile = new File(directory, base + ".z" + (part < 10 ? "0" + part : String.valueOf(part)));
            }
            current = new BufferedOutputStream(new FileOutputStream(currentFile), 65536);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            int remaining = length;
            int cursor = offset;
            while (remaining > 0) {
                if (splitSize > 0 && partWritten >= splitSize) {
                    rollover();
                }
                int canWrite = splitSize > 0
                        ? (int) Math.min(remaining, splitSize - partWritten)
                        : remaining;
                current.write(buffer, cursor, canWrite);
                partWritten += canWrite;
                total += canWrite;
                cursor += canWrite;
                remaining -= canWrite;
            }
        }

        private void rollover() throws IOException {
            current.close();
            part++;
            partWritten = 0;
            openPart();
        }

        @Override
        public long position() {
            return total;
        }

        @Override
        public int diskOf(long position) {
            for (int i = partStarts.size() - 1; i >= 0; i--) {
                if (partStarts.get(i) <= position) {
                    return i;
                }
            }
            return 0;
        }

        @Override
        public long diskStart(int disk) {
            if (disk <= 0 || disk >= partStarts.size()) {
                return 0;
            }
            return partStarts.get(disk);
        }

        @Override
        public void finish() throws IOException {
            if (finished) {
                return;
            }
            finished = true;
            current.close();
            if (splitSize > 0 && !currentFile.equals(target)) {
                if (target.exists() && !target.delete()) {
                    throw new IOException("旧的归档文件无法删除：" + target);
                }
                if (!currentFile.renameTo(target)) {
                    throw new IOException("分卷最后一块改名失败：" + currentFile + " -> " + target);
                }
            }
        }

        @Override
        public void close() throws IOException {
            finish();
        }
    }

    /**
     * 条目输出：写加密头/数据/认证码，并统计压缩后长度。
     */
    private static final class EntrySink extends OutputStream {
        private final Sink sink;
        private final Encryption encryption;
        private final char[] password;
        private ZipCrypto crypto;
        private ZipAes.AesCtr ctr;
        private Mac mac;
        private long count;
        private boolean closed;

        EntrySink(Sink sink, Encryption encryption, char[] password, int dosTime) throws IOException {
            this.sink = sink;
            this.encryption = encryption;
            this.password = password;
            try {
                if (encryption == Encryption.ZIP_CRYPTO) {
                    this.crypto = new ZipCrypto(ZipCrypto.passwordBytes(password));
                    byte check = crypto.expectedCheckByte(0, dosTime, true);
                    byte[] header = crypto.header(check);
                    sink.write(header, 0, header.length);
                    count += header.length;
                } else if (encryption.isAes()) {
                    int strength = encryption.aesStrength();
                    int saltLength = ZipAes.saltLength(strength);
                    int keyLength = ZipAes.keyLength(strength);
                    byte[] salt = new byte[saltLength];
                    new SecureRandom().nextBytes(salt);
                    sink.write(salt, 0, salt.length);
                    count += salt.length;
                    byte[] material = ZipAes.keyMaterial(password, salt, keyLength);
                    byte[] verifier = ZipAes.verifier(material, keyLength);
                    sink.write(verifier, 0, verifier.length);
                    count += verifier.length;
                    this.ctr = new ZipAes.AesCtr(ZipAes.encryptionKey(material, keyLength));
                    this.mac = ZipAes.hmac(ZipAes.macKey(material, keyLength));
                }
            } catch (java.security.GeneralSecurityException e) {
                throw new IOException("加密初始化失败：" + e.getMessage(), e);
            }
        }

        long count() {
            return count;
        }

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            if (length <= 0) {
                return;
            }
            if (encryption == Encryption.NONE) {
                sink.write(buffer, offset, length);
            } else if (encryption == Encryption.ZIP_CRYPTO) {
                byte[] encrypted = new byte[length];
                for (int i = 0; i < length; i++) {
                    encrypted[i] = crypto.encrypt(buffer[offset + i]);
                }
                sink.write(encrypted, 0, length);
            } else {
                byte[] encrypted = Arrays.copyOfRange(buffer, offset, offset + length);
                try {
                    ctr.xor(encrypted, 0, length);
                } catch (java.security.GeneralSecurityException e) {
                    throw new IOException("AES 加密失败：" + e.getMessage(), e);
                }
                mac.update(encrypted, 0, length);
                sink.write(encrypted, 0, length);
            }
            count += length;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            if (encryption.isAes()) {
                byte[] auth = Arrays.copyOfRange(mac.doFinal(), 0, ZipAes.AUTH_LENGTH);
                sink.write(auth, 0, auth.length);
                count += auth.length;
            }
        }
    }
}
