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
 * 自研 ZIP 写入器（纯 JDK）。
 *
 * <p>能力：store/deflate、**压缩等级 0–9**、**密码**（ZipCrypto 或 WinZip AES-256）、
 * **分卷**（按 splitSize 切成 {@code pkg.z01..zNN + pkg.zip}）、UTF-8 条目名、目录条目。
 * 每个条目用 data descriptor 写回真实尺寸，所以不需要把内容缓存在内存里。</p>
 *
 * <p>限制：单条目或归档超过 4GB、条目数超过 65535 需要 Zip64，写入侧当前直接报错（读取侧支持 Zip64）。</p>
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
        /** 传统 ZipCrypto（兼容性最好） */
        ZIP_CRYPTO,
        /** WinZip AES-256 */
        AES256
    }

    private final File target;
    private final List<CentralRecord> central = new ArrayList<>();
    private long splitSize;
    private int level = Deflater.DEFAULT_COMPRESSION;
    private Encryption encryption = Encryption.NONE;
    private char[] password;
    private SplitOutput out;
    private boolean finished;

    /**
     * 创建写入器（目标必须是 {@code .zip} 路径）。
     */
    public ZipWriter(File target) {
        this.target = target.getAbsoluteFile();
    }

    /**
     * 压缩等级 0–9（0 = 仅存储，{@link Deflater#DEFAULT_COMPRESSION} = 默认）。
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
     * 加密方式与密码。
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
     * 分卷大小（字节）；0 = 不分卷。最小 64KB，与主流实现一致。
     */
    public ZipWriter splitSize(long splitSize) {
        ensureConfigurable();
        if (splitSize != 0 && splitSize < 65536L) {
            throw new IllegalArgumentException("分卷大小不得小于 65536 字节（64KB）：" + splitSize);
        }
        this.splitSize = splitSize;
        return this;
    }

    private void ensureConfigurable() {
        if (out != null) {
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
        if (source == null || !source.isFile()) {
            throw new IOException("源文件不存在：" + source);
        }
        try (InputStream input = new FileInputStream(source)) {
            return add(input, entryName, source.length(), source.lastModified());
        }
    }

    /**
     * 加入内存数据。
     */
    public ZipWriter add(byte[] data, String entryName) throws IOException {
        try (InputStream input = new java.io.ByteArrayInputStream(data)) {
            return add(input, entryName, data.length, System.currentTimeMillis());
        }
    }

    /**
     * 加入目录条目（名字以 / 结尾）。
     */
    public ZipWriter addDirectory(String entryName) throws IOException {
        String name = entryName.endsWith("/") ? entryName : entryName + "/";
        ensureOutput();
        long localOffset = out.position();
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        int flags = ZipFormat.FLAG_UTF8;
        int dosTime = ZipFormat.nowDosDateTime();
        writeLocalHeader(flags, ZipFormat.METHOD_STORE, dosTime, nameBytes, new byte[0]);
        writeDataDescriptor(0, 0, 0);
        central.add(new CentralRecord(nameBytes, new byte[0], flags, ZipFormat.METHOD_STORE, dosTime, 0, 0, 0, localOffset));
        return this;
    }

    private ZipWriter add(InputStream input, String entryName, long declaredSize, long lastModified) throws IOException {
        ensureOutput();
        long localOffset = out.position();
        byte[] nameBytes = entryName.getBytes(StandardCharsets.UTF_8);
        int flags = ZipFormat.FLAG_DESCRIPTOR | ZipFormat.FLAG_UTF8;
        int actualMethod = level == Deflater.NO_COMPRESSION ? ZipFormat.METHOD_STORE : ZipFormat.METHOD_DEFLATE;
        int methodField = encryption == Encryption.AES256 ? ZipFormat.METHOD_AES : actualMethod;
        if (encryption != Encryption.NONE) {
            flags |= ZipFormat.FLAG_ENCRYPTED;
        }
        int dosTime = ZipFormat.nowDosDateTime();
        byte[] extra = encryption == Encryption.AES256
                ? aesExtra(actualMethod, ZipAes.AE_2)
                : new byte[0];
        writeLocalHeader(flags, methodField, dosTime, nameBytes, extra);

        CRC32 crc = new CRC32();
        long size = 0;
        long compressedSize;
        EntrySink sink = new EntrySink(out, encryption, password, dosTime);
        try {
            if (actualMethod == ZipFormat.METHOD_STORE) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) > 0) {
                    crc.update(buffer, 0, read);
                    size += read;
                    sink.write(buffer, 0, read);
                }
            } else {
                Deflater deflater = new Deflater(level == Deflater.DEFAULT_COMPRESSION ? Deflater.DEFAULT_COMPRESSION : level, true);
                DeflaterOutputStream compressed = new DeflaterOutputStream(sink, deflater, 8192);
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
            sink.close();
        }
        compressedSize = sink.count();
        writeDataDescriptor(crc.getValue(), compressedSize, size);
        central.add(new CentralRecord(nameBytes, extra, flags, methodField, dosTime, crc.getValue(),
                compressedSize, size, localOffset));
        return this;
    }

    private void ensureOutput() throws IOException {
        if (finished) {
            throw new IOException("归档已结束，不能再写入条目");
        }
        if (out == null) {
            out = new SplitOutput(target, splitSize);
        }
    }

    private void writeLocalHeader(int flags, int method, int dosTime, byte[] name, byte[] extra) throws IOException {
        byte[] header = new byte[30];
        ZipFormat.putU32(header, 0, ZipFormat.LOCAL_HEADER);
        ZipFormat.putU16(header, 4, 45);
        ZipFormat.putU16(header, 6, flags);
        ZipFormat.putU16(header, 8, method);
        ZipFormat.putU16(header, 10, dosTime & 0xFFFF);
        ZipFormat.putU16(header, 12, (dosTime >>> 16) & 0xFFFF);
        ZipFormat.putU32(header, 14, 0);
        ZipFormat.putU32(header, 18, 0);
        ZipFormat.putU32(header, 22, 0);
        ZipFormat.putU16(header, 26, name.length);
        ZipFormat.putU16(header, 28, extra.length);
        out.write(header, 0, header.length);
        out.write(name, 0, name.length);
        if (extra.length > 0) {
            out.write(extra, 0, extra.length);
        }
    }

    private void writeDataDescriptor(long crc, long compressedSize, long size) throws IOException {
        byte[] descriptor = new byte[16];
        ZipFormat.putU32(descriptor, 0, ZipFormat.DATA_DESCRIPTOR);
        ZipFormat.putU32(descriptor, 4, crc);
        ZipFormat.putU32(descriptor, 8, compressedSize);
        ZipFormat.putU32(descriptor, 12, size);
        out.write(descriptor, 0, descriptor.length);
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
     * 结束归档：写中央目录与 EOCD；分卷时把最后一块改名为 .zip。
     */
    public void finish() throws IOException {
        if (finished) {
            return;
        }
        ensureOutput();
        long cdOffset = out.position();
        for (CentralRecord record : central) {
            byte[] header = new byte[46];
            ZipFormat.putU32(header, 0, ZipFormat.CENTRAL_HEADER);
            ZipFormat.putU16(header, 4, 45);
            ZipFormat.putU16(header, 6, 45);
            ZipFormat.putU16(header, 8, record.flags());
            ZipFormat.putU16(header, 10, record.method());
            ZipFormat.putU16(header, 12, record.dosTime() & 0xFFFF);
            ZipFormat.putU16(header, 14, (record.dosTime() >>> 16) & 0xFFFF);
            ZipFormat.putU32(header, 16, record.crc());
            ZipFormat.putU32(header, 20, record.compressedSize());
            ZipFormat.putU32(header, 24, record.size());
            ZipFormat.putU16(header, 28, record.name().length);
            ZipFormat.putU16(header, 30, record.extra().length);
            ZipFormat.putU16(header, 32, 0);
            // 分卷归档的规范口径：本地头偏移「相对条目起始卷」，并记录卷号
            int diskNumber = out.diskOf(record.localOffset());
            long relativeOffset = record.localOffset() - out.diskStart(diskNumber);
            ZipFormat.putU16(header, 34, diskNumber);
            ZipFormat.putU16(header, 36, 0);
            ZipFormat.putU32(header, 38, 0);
            ZipFormat.putU32(header, 42, relativeOffset);
            out.write(header, 0, header.length);
            out.write(record.name(), 0, record.name().length);
            if (record.extra().length > 0) {
                out.write(record.extra(), 0, record.extra().length);
            }
        }
        long cdSize = out.position() - cdOffset;
        if (central.size() > 0xFFFF) {
            throw new IOException("条目数超过 65535，需要 Zip64（当前写入实现不支持）");
        }
        int cdDisk = out.diskOf(cdOffset);
        long cdRelativeOffset = cdOffset - out.diskStart(cdDisk);
        byte[] eocd = new byte[22];
        ZipFormat.putU32(eocd, 0, ZipFormat.END_OF_CENTRAL);
        ZipFormat.putU16(eocd, 4, cdDisk);
        ZipFormat.putU16(eocd, 6, cdDisk);
        ZipFormat.putU16(eocd, 8, central.size());
        ZipFormat.putU16(eocd, 10, central.size());
        ZipFormat.putU32(eocd, 12, cdSize);
        ZipFormat.putU32(eocd, 16, cdRelativeOffset);
        ZipFormat.putU16(eocd, 20, 0);
        out.write(eocd, 0, eocd.length);
        out.finish();
        finished = true;
    }

    @Override
    public void close() throws IOException {
        finish();
    }

    private record CentralRecord(byte[] name, byte[] extra, int flags, int method, int dosTime, long crc,
                                 long compressedSize, long size, long localOffset) {
    }

    /**
     * 单个条目的输出：负责写加密头、加密数据、AES 认证码，并统计压缩后长度。
     */
    private static final class EntrySink extends OutputStream {
        private final SplitOutput out;
        private final Encryption encryption;
        private final char[] password;
        private final int dosTime;
        private ZipCrypto crypto;
        private ZipAes.AesCtr ctr;
        private Mac mac;
        private long count;
        private boolean closed;

        EntrySink(SplitOutput out, Encryption encryption, char[] password, int dosTime) throws IOException {
            this.out = out;
            this.encryption = encryption;
            this.password = password;
            this.dosTime = dosTime;
            try {
                if (encryption == Encryption.ZIP_CRYPTO) {
                    this.crypto = new ZipCrypto(ZipCrypto.passwordBytes(password));
                    byte check = crypto.expectedCheckByte(0, dosTime, true);
                    byte[] header = crypto.header(check);
                    out.write(header, 0, header.length);
                    count += header.length;
                } else if (encryption == Encryption.AES256) {
                    int saltLength = ZipAes.saltLength(ZipAes.AE_2);
                    int keyLength = ZipAes.keyLength(ZipAes.AE_2);
                    byte[] salt = new byte[saltLength];
                    new SecureRandom().nextBytes(salt);
                    out.write(salt, 0, salt.length);
                    count += salt.length;
                    byte[] material = ZipAes.keyMaterial(password, salt, keyLength);
                    byte[] verifier = ZipAes.verifier(material, keyLength);
                    out.write(verifier, 0, verifier.length);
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
                out.write(buffer, offset, length);
            } else if (encryption == Encryption.ZIP_CRYPTO) {
                byte[] encrypted = new byte[length];
                for (int i = 0; i < length; i++) {
                    encrypted[i] = crypto.encrypt(buffer[offset + i]);
                }
                out.write(encrypted, 0, length);
            } else {
                byte[] encrypted = Arrays.copyOfRange(buffer, offset, offset + length);
                try {
                    ctr.xor(encrypted, 0, length);
                } catch (java.security.GeneralSecurityException e) {
                    throw new IOException("AES 加密失败：" + e.getMessage(), e);
                }
                mac.update(encrypted, 0, length);
                out.write(encrypted, 0, length);
            }
            count += length;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            if (encryption == Encryption.AES256) {
                byte[] auth = Arrays.copyOfRange(mac.doFinal(), 0, ZipAes.AUTH_LENGTH);
                out.write(auth, 0, auth.length);
                count += auth.length;
            }
        }
    }

    /**
     * 分卷输出：逻辑上是一个流，实际按 splitSize 切成 {@code pkg.z01..zNN + pkg.zip}。
     */
    private static final class SplitOutput extends OutputStream {
        private final File target;
        private final long splitSize;
        private final File directory;
        private final String base;
        private final java.util.List<Long> partStarts = new java.util.ArrayList<>();
        private OutputStream current;
        private File currentFile;
        private int part = 1;
        private long partWritten;
        private long total;

        SplitOutput(File target, long splitSize) throws IOException {
            this.target = target;
            this.splitSize = splitSize;
            this.directory = target.getParentFile();
            String name = target.getName();
            this.base = name.toLowerCase().endsWith(".zip") ? name.substring(0, name.length() - 4) : name;
            openPart();
            if (splitSize > 0) {
                // 分卷归档的第一块以 4 字节分卷标记 "PK\x07\x08" 开头（zip4j / 规范口径），偏移量把它算在内
                byte[] marker = new byte[4];
                ZipFormat.putU32(marker, 0, ZipFormat.DATA_DESCRIPTOR);
                current.write(marker, 0, marker.length);
                partWritten += marker.length;
                total += marker.length;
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

        /**
         * 逻辑偏移落在第几卷（0 基）。
         */
        int diskOf(long position) {
            for (int i = partStarts.size() - 1; i >= 0; i--) {
                if (partStarts.get(i) <= position) {
                    return i;
                }
            }
            return 0;
        }

        /**
         * 第 {@code disk} 卷的起始逻辑偏移。
         */
        long diskStart(int disk) {
            if (disk <= 0 || disk >= partStarts.size()) {
                return 0;
            }
            return partStarts.get(disk);
        }

        long position() {
            return total;
        }

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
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

        void finish() throws IOException {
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
    }
}
