package com.chua.common.support.network.download.extractor;

import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * TAR（ustar）解析内核：tar / tar.gz / tar.bz2 共用。
 *
 * <p>手写 ustar 头解析，不依赖 commons-compress。条目名按 UTF-8 **严格解码**，失败回退
 * ISO-8859-1（逐字节 1:1，不抛异常）；支持 `prefix` 扩展与目录条目，含路径穿越防护。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
final class TarSupport {

    /** TAR 块大小 */
    private static final int BLOCK = 512;

    private TarSupport() {
    }

    /**
     * 从 tar 流解压到目标目录（流应已解掉外层 gzip/bzip2）。
     */
    static void extractTar(InputStream input, File targetDir) throws IOException {
        byte[] header = new byte[BLOCK];
        while (true) {
            int read = readFully(input, header);
            if (read < BLOCK || isEmptyBlock(header)) {
                return;
            }
            String name = decodeString(header, 0, 100);
            long size = parseOctal(header, 124, 12);
            boolean directory = header[156] == '5';
            String prefix = decodeString(header, 345, 155);
            if (!prefix.isEmpty()) {
                name = prefix + "/" + name;
            }
            if (name.isEmpty()) {
                return;
            }
            File entry = new File(targetDir, name);
            if (!entry.getCanonicalPath().startsWith(targetDir.getCanonicalPath())) {
                log.warn("检测到 tar 路径穿越，跳过条目：{}", name);
                skipBytes(input, size + padding(size));
                continue;
            }
            if (directory) {
                entry.mkdirs();
            } else {
                File parent = entry.getParentFile();
                if (parent != null) {
                    parent.mkdirs();
                }
                try (FileOutputStream output = new FileOutputStream(entry)) {
                    copyBytes(input, output, size);
                }
                skipBytes(input, padding(size));
            }
        }
    }

    private static long padding(long size) {
        return (BLOCK - (size % BLOCK)) % BLOCK;
    }

    private static long parseOctal(byte[] header, int offset, int length) {
        String value = decodeString(header, offset, length).trim();
        if (value.isEmpty()) {
            return 0;
        }
        try {
            return Long.parseLong(value, 8);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean isEmptyBlock(byte[] block) {
        for (byte b : block) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 从字节区取字符串：最多到 NUL，按 UTF-8 严格解码、失败回退 ISO-8859-1。
     */
    private static String decodeString(byte[] data, int offset, int length) {
        int limit = Math.min(offset + length, data.length);
        int end = offset;
        while (end < limit && data[end] != 0) {
            end++;
        }
        if (end <= offset) {
            return "";
        }
        byte[] raw = Arrays.copyOfRange(data, offset, end);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(raw))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(raw, StandardCharsets.ISO_8859_1);
        }
    }

    private static int readFully(InputStream input, byte[] buffer) throws IOException {
        int total = 0;
        while (total < buffer.length) {
            int read = input.read(buffer, total, buffer.length - total);
            if (read < 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    private static void skipBytes(InputStream input, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0) {
            long skipped = input.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
                continue;
            }
            int read = input.read();
            if (read < 0) {
                return;
            }
            remaining--;
        }
    }

    private static void copyBytes(InputStream input, java.io.OutputStream output, long bytes) throws IOException {
        byte[] buffer = new byte[8192];
        long remaining = bytes;
        while (remaining > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) {
                return;
            }
            output.write(buffer, 0, read);
            remaining -= read;
        }
    }
}
