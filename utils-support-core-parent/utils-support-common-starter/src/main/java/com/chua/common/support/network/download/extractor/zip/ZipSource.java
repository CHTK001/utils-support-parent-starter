package com.chua.common.support.network.download.extractor.zip;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * ZIP 逻辑字节流的随机访问（支持分卷）。
 *
 * <p>分卷 ZIP 的语义是「一个逻辑流按 splitSize 切开」：前面的卷是 {@code pkg.z01}、
 * {@code pkg.z02}…，最后一个是 {@code pkg.zip}；中央目录记录的本地头偏移是**逻辑流里的绝对偏移**。
 * 本类把「逻辑偏移」映射到「第几个卷 + 卷内偏移」，条目跨卷时也能连续读。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class ZipSource implements Closeable {

    private final List<RandomAccessFile> channels;
    private final long[] starts;
    private final long total;

    private ZipSource(List<RandomAccessFile> channels, long[] starts, long total) {
        this.channels = channels;
        this.starts = starts;
        this.total = total;
    }

    /**
     * 打开归档：先按序号收集 {@code <base>.z01..zNN} 分卷，再把 {@code <base>.zip} 作为最后一块。
     */
    static ZipSource open(File archive) throws IOException {
        String name = archive.getName();
        String base = name.toLowerCase().endsWith(".zip") ? name.substring(0, name.length() - 4) : name;
        File dir = archive.getAbsoluteFile().getParentFile();
        List<File> parts = new ArrayList<>();
        for (int i = 1; ; i++) {
            File part = new File(dir, base + ".z" + (i < 10 ? "0" + i : String.valueOf(i)));
            if (!part.isFile()) {
                break;
            }
            parts.add(part);
        }
        parts.add(archive);
        parts.sort(Comparator.comparingInt(ZipSource::partNumber));

        List<RandomAccessFile> channels = new ArrayList<>();
        long[] starts = new long[parts.size() + 1];
        long total = 0;
        try {
            for (int i = 0; i < parts.size(); i++) {
                RandomAccessFile raf = new RandomAccessFile(parts.get(i), "r");
                channels.add(raf);
                starts[i] = total;
                total += raf.length();
            }
            starts[parts.size()] = total;
            return new ZipSource(channels, starts, total);
        } catch (IOException e) {
            closeQuietly(channels);
            throw e;
        }
    }

    private static void closeQuietly(List<RandomAccessFile> channels) {
        for (RandomAccessFile raf : channels) {
            try {
                raf.close();
            } catch (IOException ignored) {
                // 原始异常优先
            }
        }
    }

    /**
     * 分卷序号：{@code pkg.z01} → 1，{@code pkg.zip} → {@link Integer#MAX_VALUE}（最后一块）。
     */
    private static int partNumber(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
        if ("zip".equals(ext)) {
            return Integer.MAX_VALUE;
        }
        if (ext.length() > 1 && ext.charAt(0) == 'z') {
            try {
                return Integer.parseInt(ext.substring(1));
            } catch (NumberFormatException ignored) {
                return Integer.MAX_VALUE - 1;
            }
        }
        return Integer.MAX_VALUE - 1;
    }

    /**
     * 第 {@code disk} 卷在逻辑流里的起始偏移（分卷归档的本地头偏移是「相对该卷」的）。
     */
    long partStart(int disk) {
        if (disk < 0 || disk >= channels.size()) {
            return 0;
        }
        return starts[disk];
    }

    /**
     * 分卷数量。
     */
    int partCount() {
        return channels.size();
    }

    /**
     * 逻辑流总长度。
     */
    long size() {
        return total;
    }

    /**
     * 在逻辑偏移处读满 {@code length} 字节（可跨卷）。
     */
    byte[] read(long offset, int length) throws IOException {
        if (length < 0) {
            throw new IOException("读取长度为负：" + length);
        }
        byte[] buffer = new byte[length];
        int read = read(offset, buffer, 0, length);
        if (read < length) {
            throw new EOFException("ZIP 读取越界 offset=" + offset + " length=" + length + " actual=" + read + " size=" + total);
        }
        return buffer;
    }

    /**
     * 在逻辑偏移处读至多 {@code length} 字节，返回实际读到的字节数。
     */
    int read(long offset, byte[] buffer, int bufferOffset, int length) throws IOException {
        if (offset < 0 || offset >= total || length <= 0) {
            return 0;
        }
        int part = locate(offset);
        int read = 0;
        while (read < length && part < channels.size()) {
            long inPart = offset + read - starts[part];
            long partLength = starts[part + 1] - starts[part];
            if (inPart < 0) {
                break;
            }
            int available = (int) Math.min(length - read, partLength - inPart);
            if (available <= 0) {
                part++;
                continue;
            }
            RandomAccessFile raf = channels.get(part);
            raf.seek(inPart);
            raf.readFully(buffer, bufferOffset + read, available);
            read += available;
            part++;
        }
        return read;
    }

    /**
     * 逻辑偏移所在的分卷下标（二分）。
     */
    private int locate(long offset) {
        int lo = 0;
        int hi = channels.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (starts[mid] <= offset) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /**
     * 逻辑区间上的输入流（条目数据可能跨卷）。
     */
    InputStream stream(long offset, long length) {
        return new InputStream() {
            private long position = offset;
            private long remaining = length;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int read = read(one, 0, 1);
                return read <= 0 ? -1 : (one[0] & 0xFF);
            }

            @Override
            public int read(byte[] buffer, int bufferOffset, int readLength) throws IOException {
                if (remaining <= 0) {
                    return -1;
                }
                int want = (int) Math.min(readLength, remaining);
                int read = ZipSource.this.read(position, buffer, bufferOffset, want);
                if (read <= 0) {
                    return -1;
                }
                position += read;
                remaining -= read;
                return read;
            }

            @Override
            public long skip(long count) {
                long skipped = Math.min(count, remaining);
                position += skipped;
                remaining -= skipped;
                return skipped;
            }

            @Override
            public int available() {
                return (int) Math.min(Integer.MAX_VALUE, remaining);
            }
        };
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        for (RandomAccessFile raf : channels) {
            try {
                raf.close();
            } catch (IOException e) {
                failure = e;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
