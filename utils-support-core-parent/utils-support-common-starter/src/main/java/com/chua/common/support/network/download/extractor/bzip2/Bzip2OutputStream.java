package com.chua.common.support.network.download.extractor.bzip2;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.PriorityQueue;

/**
 * bzip2 压缩流（自研，纯 JDK）。
 *
 * <p>与 {@link Bzip2InputStream} 对称：BZh 头 → RLE1 → BWT（循环移位排序）→ MTF → RUNA/RUNB
 * → 分组 Huffman → 块 CRC / combined CRC。支持多块与 blockSize 1..9；bzip2 格式本身没有加密层，
 * 需要加密时请在流外封装 AES 等算法。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class Bzip2OutputStream extends OutputStream {

    /** 块起始魔数（48 位） */
    private static final long BLOCK_MAGIC = 0x314159265359L;
    /** 流结束魔数（48 位） */
    private static final long EOS_MAGIC = 0x177245385090L;

    private static final int GROUP_SIZE = 50;
    private static final int MAX_SELECTORS = 18002;
    private static final int MAX_CODE_LEN = 20;
    /** RLE1 单段游程上限（与 bzip2 实现一致，计数位为 len-4 ≤ 251） */
    private static final int RUN_CHUNK = 255;

    private static final int[] CRC_TABLE = buildCrcTable();

    private final OutputStream out;
    private final int level;
    private final int maxBlock;
    private final byte[] block;

    private int blockLength;
    private int blockCrc = 0xFFFFFFFF;
    private int combinedCrc;

    private int runByte = -1;
    private int runLength;

    private boolean finished;
    private boolean closed;

    private long bitBuffer;
    private int bitsInBuffer;

    private int[] bwtP;
    private int[] bwtPn;
    private int[] bwtC;
    private int[] bwtCn;
    private int[] bwtCnt;

    /**
     * 使用缺省级别 9 创建压缩流。
     */
    public Bzip2OutputStream(OutputStream out) throws IOException {
        this(out, 9);
    }

    /**
     * 用底层输出流创建压缩流并写出 BZh 头。
     *
     * @param out       底层输出流（不在此处关闭）
     * @param blockSize 块大小级别 1..9（对应 100k..900k 字节的 RLE1 块）
     */
    public Bzip2OutputStream(OutputStream out, int blockSize) throws IOException {
        if (out == null) {
            throw new NullPointerException("out");
        }
        if (blockSize < 1 || blockSize > 9) {
            throw new IllegalArgumentException("bzip2 块大小级别必须为 1..9：" + blockSize);
        }
        this.out = out;
        this.level = blockSize;
        this.maxBlock = blockSize * 100_000 - 19;
        this.block = new byte[maxBlock];
        out.write('B');
        out.write('Z');
        out.write('h');
        out.write('0' + blockSize);
    }

    @Override
    public void write(int b) throws IOException {
        ensureOpen();
        acceptByte(b & 0xFF);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        ensureOpen();
        if (b == null) {
            throw new NullPointerException("b");
        }
        if (off < 0 || len < 0 || off + len > b.length) {
            throw new IndexOutOfBoundsException();
        }
        for (int i = 0; i < len; i++) {
            acceptByte(b[off + i] & 0xFF);
        }
    }

    @Override
    public void flush() throws IOException {
        ensureOpen();
        out.flush();
    }

    /**
     * 结束 bzip2 流（写出尾部块、EOS 魔数与 combined CRC），不关闭底层流。
     * 重复调用安全。
     */
    public void finish() throws IOException {
        if (finished) {
            return;
        }
        if (closed) {
            throw new IOException("bzip2 流已关闭");
        }
        flushRun();
        if (blockLength > 0) {
            finishBlock();
        }
        writeBits(EOS_MAGIC, 48);
        writeBits(combinedCrc & 0xFFFFFFFFL, 32);
        flushBits();
        out.flush();
        finished = true;
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        try {
            finish();
        } finally {
            closed = true;
            out.close();
        }
    }

    private void ensureOpen() throws IOException {
        if (closed || finished) {
            throw new IOException("bzip2 流已关闭或已结束");
        }
    }

    private void acceptByte(int value) throws IOException {
        if (runLength > 0 && runByte == value) {
            runLength++;
            if (runLength == RUN_CHUNK) {
                flushRun();
            }
        } else {
            flushRun();
            runByte = value;
            runLength = 1;
        }
    }

    /**
     * 把当前游程按 RLE1 写入块缓冲（每段 ≤ 255 字节；不足 4 字节的字面写出）。
     */
    private void flushRun() throws IOException {
        if (runLength == 0) {
            return;
        }
        int encodedLength = runLength < 4 ? runLength : 5;
        if (blockLength + encodedLength > maxBlock) {
            finishBlock();
        }
        if (runLength < 4) {
            for (int i = 0; i < runLength; i++) {
                block[blockLength++] = (byte) runByte;
            }
        } else {
            block[blockLength++] = (byte) runByte;
            block[blockLength++] = (byte) runByte;
            block[blockLength++] = (byte) runByte;
            block[blockLength++] = (byte) runByte;
            block[blockLength++] = (byte) (runLength - 4);
        }
        int crc = blockCrc;
        for (int i = 0; i < runLength; i++) {
            crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ runByte) & 0xFF];
        }
        blockCrc = crc;
        runLength = 0;
    }

    private void finishBlock() throws IOException {
        if (blockLength == 0) {
            return;
        }
        int storedCrc = ~blockCrc;
        writeBlock(storedCrc);
        combinedCrc = Integer.rotateLeft(combinedCrc, 1) ^ storedCrc;
        blockLength = 0;
        blockCrc = 0xFFFFFFFF;
    }

    private void writeBlock(int storedCrc) throws IOException {
        int n = blockLength;
        byte[] lastColumn = new byte[n];
        int origPtr = bwtSort(n, lastColumn);

        writeBits(BLOCK_MAGIC, 48);
        writeBits(storedCrc & 0xFFFFFFFFL, 32);
        writeBits(0, 1);
        writeBits(origPtr & 0xFFFFFFL, 24);

        writeCompressedData(lastColumn, n);
    }

    /**
     * 对 RLE1 块做 BWT 排序，产出最后一列与原始串所在行号（origPtr）。
     */
    private int bwtSort(int n, byte[] lastColumn) {
        if (n == 1) {
            lastColumn[0] = block[0];
            return 0;
        }
        ensureBwtArrays(n);
        int[] p = bwtP;
        int[] pn = bwtPn;
        int[] c = bwtC;
        int[] cn = bwtCn;
        int[] cnt = bwtCnt;

        // 初始按首字节计数排序
        Arrays.fill(cnt, 0, 256, 0);
        for (int i = 0; i < n; i++) {
            cnt[block[i] & 0xFF]++;
        }
        int sum = 0;
        for (int v = 0; v < 256; v++) {
            int count = cnt[v];
            cnt[v] = sum;
            sum += count;
        }
        for (int i = 0; i < n; i++) {
            p[cnt[block[i] & 0xFF]++] = i;
        }
        c[p[0]] = 0;
        int classes = 1;
        for (int i = 1; i < n; i++) {
            if (block[p[i]] != block[p[i - 1]]) {
                classes++;
            }
            c[p[i]] = classes - 1;
        }

        // 前缀倍增：按 (c[i], c[(i+shift)%n]) 排序循环移位
        for (int shift = 1; shift < n && classes < n; shift <<= 1) {
            for (int i = 0; i < n; i++) {
                int v = p[i] - shift;
                if (v < 0) {
                    v += n;
                }
                pn[i] = v;
            }
            Arrays.fill(cnt, 0, classes, 0);
            for (int i = 0; i < n; i++) {
                cnt[c[pn[i]]]++;
            }
            sum = 0;
            for (int k = 0; k < classes; k++) {
                int count = cnt[k];
                cnt[k] = sum;
                sum += count;
            }
            for (int i = 0; i < n; i++) {
                int v = pn[i];
                p[cnt[c[v]]++] = v;
            }
            cn[p[0]] = 0;
            int newClasses = 1;
            for (int i = 1; i < n; i++) {
                int cur1 = c[p[i]];
                int cur2 = c[p[i] + shift >= n ? p[i] + shift - n : p[i] + shift];
                int prev1 = c[p[i - 1]];
                int prev2 = c[p[i - 1] + shift >= n ? p[i - 1] + shift - n : p[i - 1] + shift];
                if (cur1 != prev1 || cur2 != prev2) {
                    newClasses++;
                }
                cn[p[i]] = newClasses - 1;
            }
            int[] tmp = c;
            c = cn;
            cn = tmp;
            classes = newClasses;
        }

        int origPtr = 0;
        for (int i = 0; i < n; i++) {
            if (p[i] == 0) {
                origPtr = i;
                break;
            }
        }
        for (int i = 0; i < n; i++) {
            int start = p[i];
            lastColumn[i] = block[start == 0 ? n - 1 : start - 1];
        }
        return origPtr;
    }

    private void ensureBwtArrays(int n) {
        if (bwtP == null || bwtP.length < n) {
            bwtP = new int[n];
            bwtPn = new int[n];
            bwtC = new int[n];
            bwtCn = new int[n];
            bwtCnt = new int[Math.max(n, 256)];
        }
    }

    /**
     * 写出符号映射 + nGroups/nSelectors + selectors + Huffman 码长表 + 编码后的符号流。
     */
    private void writeCompressedData(byte[] lastColumn, int n) throws IOException {
        boolean[] inUse = new boolean[256];
        for (int i = 0; i < n; i++) {
            inUse[lastColumn[i] & 0xFF] = true;
        }

        // 符号映射表（按 16 字节分组）
        int inUse16 = 0;
        for (int i = 0; i < 16; i++) {
            for (int j = 0; j < 16; j++) {
                if (inUse[(i << 4) + j]) {
                    inUse16 |= 1 << (15 - i);
                    break;
                }
            }
        }
        writeBits(inUse16, 16);
        for (int i = 0; i < 16; i++) {
            if ((inUse16 & (1 << (15 - i))) == 0) {
                continue;
            }
            int bits = 0;
            for (int j = 0; j < 16; j++) {
                if (inUse[(i << 4) + j]) {
                    bits |= 1 << (15 - j);
                }
            }
            writeBits(bits, 16);
        }

        int[] seqToUnseq = new int[256];
        int nInUse = 0;
        for (int v = 0; v < 256; v++) {
            if (inUse[v]) {
                seqToUnseq[nInUse++] = v;
            }
        }
        int alphaSize = nInUse + 2;

        // MTF + RUNA/RUNB（零游程按双射二进制编码）
        byte[] mtf = new byte[nInUse];
        for (int i = 0; i < nInUse; i++) {
            mtf[i] = (byte) seqToUnseq[i];
        }
        int[] symbols = new int[n + 16];
        int symCount = 0;
        int zeroRun = 0;
        for (int i = 0; i < n; i++) {
            int value = lastColumn[i] & 0xFF;
            int index = 0;
            while ((mtf[index] & 0xFF) != value) {
                index++;
            }
            if (index == 0) {
                zeroRun++;
            } else {
                if (zeroRun > 0) {
                    symCount = emitZeroRun(symbols, symCount, zeroRun);
                    zeroRun = 0;
                }
                symbols[symCount++] = index + 1;
                byte v = mtf[index];
                System.arraycopy(mtf, 0, mtf, 1, index);
                mtf[0] = v;
            }
        }
        if (zeroRun > 0) {
            symCount = emitZeroRun(symbols, symCount, zeroRun);
        }
        symbols[symCount++] = nInUse + 1;
        int nMTF = symCount;

        int nSelectors = (nMTF + GROUP_SIZE - 1) / GROUP_SIZE;
        if (nSelectors > MAX_SELECTORS) {
            throw new IOException("bzip2 selector 数量超出上限：" + nSelectors);
        }
        int nGroups;
        if (nMTF < 200) {
            nGroups = 2;
        } else if (nMTF < 600) {
            nGroups = 3;
        } else if (nMTF < 1200) {
            nGroups = 4;
        } else if (nMTF < 2400) {
            nGroups = 5;
        } else {
            nGroups = 6;
        }

        int[] selectors = new int[nSelectors];
        for (int i = 0; i < nSelectors; i++) {
            selectors[i] = i % nGroups;
        }
        for (int iter = 0; iter < 4; iter++) {
            int[][] freq = new int[nGroups][alphaSize];
            for (int k = 0; k < nMTF; k++) {
                freq[selectors[k / GROUP_SIZE]][symbols[k]]++;
            }
            int[][] lens = new int[nGroups][];
            for (int g = 0; g < nGroups; g++) {
                lens[g] = makeCodeLengths(freq[g], alphaSize);
            }
            boolean changed = false;
            for (int s = 0; s < nSelectors; s++) {
                int from = s * GROUP_SIZE;
                int to = Math.min(nMTF, from + GROUP_SIZE);
                int bestGroup = 0;
                int bestCost = Integer.MAX_VALUE;
                for (int g = 0; g < nGroups; g++) {
                    int[] l = lens[g];
                    int cost = 0;
                    for (int k = from; k < to; k++) {
                        cost += l[symbols[k]];
                    }
                    if (cost < bestCost) {
                        bestCost = cost;
                        bestGroup = g;
                    }
                }
                if (selectors[s] != bestGroup) {
                    selectors[s] = bestGroup;
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }

        // 以最终 selector 分布重建码长表与码字
        int[][] freqFinal = new int[nGroups][alphaSize];
        for (int k = 0; k < nMTF; k++) {
            freqFinal[selectors[k / GROUP_SIZE]][symbols[k]]++;
        }
        int[][] lengths = new int[nGroups][];
        int[][] codes = new int[nGroups][];
        for (int g = 0; g < nGroups; g++) {
            lengths[g] = makeCodeLengths(freqFinal[g], alphaSize);
            codes[g] = buildCodes(lengths[g], alphaSize);
        }

        writeBits(nGroups, 3);
        writeBits(nSelectors, 15);

        // selectors：MTF + unary（j 个 1 后跟 0）
        int[] positions = {0, 1, 2, 3, 4, 5};
        for (int s = 0; s < nSelectors; s++) {
            int sel = selectors[s];
            int j = 0;
            while (positions[j] != sel) {
                j++;
            }
            for (int t = 0; t < j; t++) {
                writeBits(1, 1);
            }
            writeBits(0, 1);
            int value = positions[j];
            System.arraycopy(positions, 0, positions, 1, j);
            positions[0] = value;
        }

        // Huffman 码长表（5 位初始码长 + 每符号差分终止于 0）
        for (int g = 0; g < nGroups; g++) {
            int[] len = lengths[g];
            int curr = len[0];
            writeBits(curr, 5);
            for (int s = 0; s < alphaSize; s++) {
                while (curr < len[s]) {
                    writeBits(2, 2);
                    curr++;
                }
                while (curr > len[s]) {
                    writeBits(3, 2);
                    curr--;
                }
                writeBits(0, 1);
            }
        }

        // 符号流
        for (int k = 0; k < nMTF; k++) {
            int sym = symbols[k];
            int g = selectors[k / GROUP_SIZE];
            writeBits(codes[g][sym], lengths[g][sym]);
        }
    }

    private static int emitZeroRun(int[] symbols, int pos, int zeroRun) {
        int z = zeroRun;
        while (z > 0) {
            if ((z & 1) != 0) {
                symbols[pos++] = 0;
                z = (z - 1) >> 1;
            } else {
                symbols[pos++] = 1;
                z = (z - 2) >> 1;
            }
        }
        return pos;
    }

    /**
     * 长度受限 Huffman 码长（上限 {@link #MAX_CODE_LEN}）：超限时按 bzip2 方式减半权重重建。
     */
    private static int[] makeCodeLengths(int[] freq, int alphaSize) {
        int[] weight = new int[alphaSize];
        for (int i = 0; i < alphaSize; i++) {
            weight[i] = Math.max(freq[i], 1);
        }
        int[] lengths = new int[alphaSize];
        while (true) {
            int[] parent = new int[alphaSize * 2];
            Arrays.fill(parent, -1);
            PriorityQueue<Node> pq = new PriorityQueue<>();
            for (int i = 0; i < alphaSize; i++) {
                pq.add(new Node(weight[i], i));
            }
            int next = alphaSize;
            while (pq.size() > 1) {
                Node a = pq.poll();
                Node b = pq.poll();
                int id = next++;
                parent[a.id] = id;
                parent[b.id] = id;
                pq.add(new Node(a.weight + b.weight, id));
            }
            int maxDepth = 0;
            for (int i = 0; i < alphaSize; i++) {
                int depth = 0;
                int node = i;
                while (parent[node] != -1) {
                    node = parent[node];
                    depth++;
                }
                lengths[i] = depth;
                if (depth > maxDepth) {
                    maxDepth = depth;
                }
            }
            if (maxDepth <= MAX_CODE_LEN) {
                return lengths;
            }
            for (int i = 0; i < alphaSize; i++) {
                weight[i] = 1 + (weight[i] >> 1);
            }
        }
    }

    /**
     * 按 bzip2 规范 Huffman 口径（perm 排序 = 长度升序、同长度符号升序）分配码字。
     */
    private static int[] buildCodes(int[] lengths, int alphaSize) {
        int minLen = Integer.MAX_VALUE;
        int maxLen = 0;
        for (int i = 0; i < alphaSize; i++) {
            if (lengths[i] < minLen) {
                minLen = lengths[i];
            }
            if (lengths[i] > maxLen) {
                maxLen = lengths[i];
            }
        }
        int[] codes = new int[alphaSize];
        int vec = 0;
        for (int len = minLen; len <= maxLen; len++) {
            for (int i = 0; i < alphaSize; i++) {
                if (lengths[i] == len) {
                    codes[i] = vec++;
                }
            }
            vec <<= 1;
        }
        return codes;
    }

    private void writeBits(long value, int count) throws IOException {
        int remaining = count;
        long v = value;
        while (remaining > 0) {
            int space = 8 - bitsInBuffer;
            int take = Math.min(space, remaining);
            int shift = remaining - take;
            long chunk = (v >>> shift) & ((1L << take) - 1L);
            bitBuffer = (bitBuffer << take) | chunk;
            bitsInBuffer += take;
            remaining -= take;
            if (bitsInBuffer == 8) {
                out.write((int) (bitBuffer & 0xFF));
                bitBuffer = 0;
                bitsInBuffer = 0;
            }
        }
    }

    private void flushBits() throws IOException {
        if (bitsInBuffer > 0) {
            out.write((int) ((bitBuffer << (8 - bitsInBuffer)) & 0xFF));
            bitBuffer = 0;
            bitsInBuffer = 0;
        }
    }

    private static final class Node implements Comparable<Node> {
        final int weight;
        final int id;

        Node(int weight, int id) {
            this.weight = weight;
            this.id = id;
        }

        @Override
        public int compareTo(Node other) {
            if (weight != other.weight) {
                return Integer.compare(weight, other.weight);
            }
            return Integer.compare(id, other.id);
        }
    }

    /**
     * bzip2 用的 CRC-32（多项式 0x04C11DB7，MSB 优先，与 zlib 的反射实现不同）。
     */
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
}
