package com.chua.common.support.network.download.extractor.bzip2;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/**
 * bzip2 解压流（自研，纯 JDK）。
 *
 * <p>BZh 头 → 块解码（Huffman + MTF + RUNA/RUNB）→ 逆 BWT → RLE1 还原 → 块 CRC 校验。
 * 支持多块与流结束 CRC（combined CRC）；压缩方向见 {@link Bzip2OutputStream}。
 * 不支持 bzip 0.9.5 的 randomization 位（遇到直接报可读错误，现代包都是 0）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class Bzip2InputStream extends InputStream {

    /** 块起始魔数（48 位） */
    private static final long BLOCK_MAGIC = 0x314159265359L;
    /** 流结束魔数（48 位） */
    private static final long EOS_MAGIC = 0x177245385090L;

    private static final int MAX_GROUPS = 6;
    private static final int GROUP_SIZE = 50;
    private static final int MAX_ALPHA_SIZE = 258;
    private static final int MAX_CODE_LEN = 23;
    private static final int MAX_SELECTORS = 18002;
    private static final int MAX_BLOCK = 900_000;

    private final BitReader bits;
    private final int blockSize;
    private byte[] out = new byte[MAX_BLOCK + 16];
    private int outPosition;
    private int outLength;
    private boolean endOfStream;
    private int combinedCrc;

    /**
     * 用底层输入流构造（必须处于流的起点）。
     */
    public Bzip2InputStream(InputStream source) throws IOException {
        this.bits = new BitReader(source);
        if (bits.readBits(8) != 'B' || bits.readBits(8) != 'Z' || bits.readBits(8) != 'h') {
            throw new IOException("不是 bzip2 流（缺少 BZh 头）");
        }
        int level = (int) bits.readBits(8) - '0';
        if (level < 1 || level > 9) {
            throw new IOException("bzip2 块大小非法：BZh" + level);
        }
        this.blockSize = level * 100_000;
        loadBlock();
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int read = read(one, 0, 1);
        return read <= 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        int total = 0;
        while (total < length) {
            if (outPosition >= outLength && !loadNext()) {
                return total == 0 ? -1 : total;
            }
            int chunk = Math.min(length - total, outLength - outPosition);
            System.arraycopy(out, outPosition, buffer, offset + total, chunk);
            outPosition += chunk;
            total += chunk;
        }
        return total;
    }

    private boolean loadNext() throws IOException {
        if (endOfStream) {
            return false;
        }
        outPosition = 0;
        outLength = 0;
        loadBlock();
        return outLength > 0 || !endOfStream;
    }

    /**
     * 解码一个块到 {@link #out}；遇到流结束则置位 endOfStream。
     */
    private void loadBlock() throws IOException {
        long magic = bits.readBitsLong(48);
        if (magic == EOS_MAGIC) {
            int expected = (int) bits.readBits(32);
            if (expected != combinedCrc) {
                throw new IOException("bzip2 流 CRC 校验失败（期望 " + Integer.toHexString(expected)
                        + "，实际 " + Integer.toHexString(combinedCrc) + "）");
            }
            endOfStream = true;
            outLength = 0;
            return;
        }
        if (magic != BLOCK_MAGIC) {
            throw new IOException("bzip2 块魔数非法：" + Long.toHexString(magic));
        }
        int storedCrc = (int) bits.readBits(32);
        if (bits.readBit() != 0) {
            throw new IOException("bzip2 randomization 位为 1（bzip 0.9.5 旧格式），当前实现不支持");
        }
        int origPtr = (int) bits.readBits(24);

        // 符号映射表
        boolean[] inUse16 = new boolean[16];
        for (int i = 0; i < 16; i++) {
            inUse16[i] = bits.readBit() != 0;
        }
        byte[] seqToUnseq = new byte[256];
        int nInUse = 0;
        for (int i = 0; i < 16; i++) {
            if (!inUse16[i]) {
                continue;
            }
            for (int j = 0; j < 16; j++) {
                if (bits.readBit() != 0) {
                    seqToUnseq[nInUse++] = (byte) (i * 16 + j);
                }
            }
        }
        if (nInUse == 0) {
            throw new IOException("bzip2 符号表为空");
        }
        int alphaSize = nInUse + 2;

        int nGroups = (int) bits.readBits(3);
        if (nGroups < 2 || nGroups > MAX_GROUPS) {
            throw new IOException("bzip2 组数非法：" + nGroups);
        }
        int nSelectors = (int) bits.readBits(15);
        if (nSelectors < 1 || nSelectors > MAX_SELECTORS) {
            throw new IOException("bzip2 selector 数量非法：" + nSelectors);
        }
        int[] selectors = new int[MAX_SELECTORS];
        int[] positions = {0, 1, 2, 3, 4, 5};
        for (int i = 0; i < nSelectors; i++) {
            int j = 0;
            while (bits.readBit() != 0) {
                j++;
                if (j >= nGroups) {
                    throw new IOException("bzip2 selector MTF 越界");
                }
            }
            int value = positions[j];
            System.arraycopy(positions, 0, positions, 1, j);
            positions[0] = value;
            selectors[i] = value;
        }

        // Huffman 码长表
        HuffmanDecoder[] decoders = new HuffmanDecoder[nGroups];
        byte[] lengths = new byte[MAX_ALPHA_SIZE];
        for (int group = 0; group < nGroups; group++) {
            int current = (int) bits.readBits(5);
            for (int symbol = 0; symbol < alphaSize; symbol++) {
                while (bits.readBit() != 0) {
                    if (bits.readBit() == 0) {
                        current++;
                    } else {
                        current--;
                    }
                    if (current < 1 || current > 20) {
                        throw new IOException("bzip2 码长越界：" + current);
                    }
                }
                lengths[symbol] = (byte) current;
            }
            decoders[group] = new HuffmanDecoder(lengths, alphaSize);
        }

        // Huffman 解码 + MTF + RUNA/RUNB
        int[] block = new int[MAX_BLOCK + 1];
        int blockLength = 0;
        byte[] mtf = seqToUnseq.clone();
        SymbolReader reader = new SymbolReader(decoders, selectors, nSelectors);
        int symbol = reader.next(bits);
        while (true) {
            if (symbol <= 1) {
                // RUNA/RUNB：双射二进制计数（digit ∈ {1,2}，权 1,2,4,...）
                int run = 0;
                int weight = 1;
                do {
                    run += symbol == 0 ? weight : 2 * weight;
                    weight <<= 1;
                    if (weight < 0 || blockLength + run > blockSize) {
                        throw new IOException("bzip2 零游程非法或超出块大小");
                    }
                    symbol = reader.next(bits);
                } while (symbol <= 1);
                for (int i = 0; i < run; i++) {
                    // MTF 索引 0 = 「与上一个字节相同」，所以零游程输出的是 MTF 队首字节，不是字面 0
                    block[blockLength++] = mtf[0] & 0xFF;
                }
                continue;
            }
            if (symbol == nInUse + 1) {
                break;
            }
            int index = symbol - 1;
            byte value = mtf[index];
            System.arraycopy(mtf, 0, mtf, 1, index);
            mtf[0] = value;
            if (blockLength >= blockSize) {
                throw new IOException("bzip2 块数据超出块大小");
            }
            block[blockLength++] = value & 0xFF;
            symbol = reader.next(bits);
        }

        // 逆 BWT
        int[] t = new int[blockLength];
        int[] counts = new int[256];
        for (int i = 0; i < blockLength; i++) {
            counts[block[i]]++;
        }
        int sum = 0;
        for (int i = 0; i < 256; i++) {
            int c = counts[i];
            counts[i] = sum;
            sum += c;
        }
        for (int i = 0; i < blockLength; i++) {
            t[counts[block[i]]++] = i;
        }
        int row = origPtr;
        byte[] bwt = new byte[blockLength];
        for (int i = 0; i < blockLength; i++) {
            row = t[row];
            bwt[i] = (byte) block[row];
        }

        // RLE1 还原 + CRC
        int crc = 0xFFFFFFFF;
        outPosition = 0;
        int length = 0;
        int i = 0;
        while (i < blockLength) {
            byte value = bwt[i];
            int run = 1;
            while (i + run < blockLength && bwt[i + run] == value && run < 4) {
                run++;
            }
            if (run == 4) {
                int extra = i + run < blockLength ? (bwt[i + run] & 0xFF) : 0;
                i += run + 1;
                run += extra;
            } else {
                i += run;
            }
            ensureOutCapacity(length + run);
            for (int k = 0; k < run; k++) {
                out[length++] = value;
                crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ (value & 0xFF)) & 0xFF];
            }
        }

        // 最后 4 字节的 CRC 覆盖整个块，校验前先算完；combined 每块旋转左移 1 位再异或
        crc = ~crc;
        if (crc != storedCrc) {
            throw new IOException("bzip2 块 CRC 校验失败（期望 " + Integer.toHexString(storedCrc)
                    + "，实际 " + Integer.toHexString(crc) + "）");
        }
        combinedCrc = Integer.rotateLeft(combinedCrc, 1) ^ storedCrc;
        outLength = length;
    }

    /**
     * RLE1 展开后的输出可能远超块大小（如全同字节块），输出缓冲按需几何扩容。
     */
    private void ensureOutCapacity(int required) {
        if (required <= out.length) {
            return;
        }
        int newCapacity = out.length;
        while (newCapacity < required) {
            newCapacity = newCapacity + (newCapacity >> 1) + 16;
        }
        out = Arrays.copyOf(out, newCapacity);
    }

    /**
     * bzip2 用的 CRC-32（多项式 0x04C11DB7，MSB 优先，与 zlib 的反射实现不同）。
     */
    private static final int[] CRC_TABLE = buildCrcTable();

    private static int[] buildCrcTable() {
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int crc = i << 24;
            for (int j = 0; j < 8; j++) {
                crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
            }
            table[i] = crc;
        }
        return table;
    }

    @Override
    public void close() throws IOException {
        bits.close();
    }

    /**
     * MSB 优先的位读取器。
     */
    private static final class BitReader {
        private final InputStream in;
        private int buffer;
        private int bitCount;

        BitReader(InputStream in) {
            this.in = in;
        }

        int readBit() throws IOException {
            if (bitCount == 0) {
                buffer = in.read();
                if (buffer < 0) {
                    throw new IOException("bzip2 流提前结束");
                }
                bitCount = 8;
            }
            bitCount--;
            return (buffer >>> bitCount) & 1;
        }

        long readBits(int count) throws IOException {
            long value = 0;
            for (int i = 0; i < count; i++) {
                value = (value << 1) | readBit();
            }
            return value;
        }

        long readBitsLong(int count) throws IOException {
            return readBits(count);
        }

        void close() throws IOException {
            in.close();
        }
    }

    /**
     * 按 selector 分组读取 Huffman 符号（每 50 个符号换一次表）。
     */
    private static final class SymbolReader {

        private final HuffmanDecoder[] decoders;
        private final int[] selectors;
        private final int selectorCount;
        private int groupNo = -1;
        private int groupPosition;
        private HuffmanDecoder decoder;

        SymbolReader(HuffmanDecoder[] decoders, int[] selectors, int selectorCount) {
            this.decoders = decoders;
            this.selectors = selectors;
            this.selectorCount = selectorCount;
        }

        int next(BitReader bits) throws IOException {
            if (groupPosition == 0) {
                groupNo++;
                if (groupNo >= selectorCount) {
                    throw new IOException("bzip2 selector 用尽");
                }
                decoder = decoders[selectors[groupNo]];
                groupPosition = GROUP_SIZE;
            }
            groupPosition--;
            return decoder.decode(bits);
        }
    }

    /**
     * 规范 Huffman 解码（严格按 bzip2 的 base/limit/perm 口径）。
     */
    private static final class HuffmanDecoder {

        private final int[] limit = new int[MAX_CODE_LEN + 2];
        private final int[] base = new int[MAX_CODE_LEN + 2];
        private final int[] perm;
        private final int minLength;
        private final int maxLength;

        HuffmanDecoder(byte[] lengths, int alphaSize) {
            int min = MAX_CODE_LEN;
            int max = 0;
            for (int i = 0; i < alphaSize; i++) {
                int length = lengths[i];
                if (length < min) {
                    min = length;
                }
                if (length > max) {
                    max = length;
                }
            }
            this.minLength = min;
            this.maxLength = max;
            this.perm = new int[alphaSize];
            int position = 0;
            for (int length = min; length <= max; length++) {
                for (int symbol = 0; symbol < alphaSize; symbol++) {
                    if (lengths[symbol] == length) {
                        perm[position++] = symbol;
                    }
                }
            }
            for (int i = 0; i < alphaSize; i++) {
                base[lengths[i] + 1]++;
            }
            for (int i = 1; i <= MAX_CODE_LEN + 1; i++) {
                base[i] += base[i - 1];
            }
            int vec = 0;
            for (int length = min; length <= max; length++) {
                vec += base[length + 1] - base[length];
                limit[length] = vec - 1;
                vec <<= 1;
            }
            for (int length = min + 1; length <= max; length++) {
                base[length] = ((limit[length - 1] + 1) << 1) - base[length];
            }
        }

        int decode(BitReader bits) throws IOException {
            int length = minLength;
            int value = (int) bits.readBits(length);
            while (length <= maxLength && value > limit[length]) {
                length++;
                value = (value << 1) | bits.readBit();
            }
            if (length > maxLength) {
                throw new IOException("bzip2 Huffman 码非法（超过最大码长）");
            }
            int index = value - base[length];
            if (index < 0 || index >= perm.length) {
                throw new IOException("bzip2 Huffman 符号索引越界：" + index);
            }
            return perm[index];
        }
    }
}
