package com.chua.common.support.lang.algorithm.crypto;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link StreamCodec} 门户测试：字节流加解密（与 {@link Codec} 的「字符串↔十六进制」并列）。
 *
 * <p>门户口径：调用方只经 {@link StreamCodec#buildStream(String, String)} 取实现、
 * 用 {@link StreamCodec#open(InputStream, OutputStream, boolean)} 拿到加解密流对，
 * 因此断言全部落在门户入口，不为 AesGcmStreamCodec / KeyLogStreamCodec 建独立测试。</p>
 *
 * <p>两类实现的语义差异是契约的一部分：</p>
 * <ul>
 *   <li>{@code aes-gcm} —— 预共享密钥，两端各自独立 open，不需要握手；</li>
 *   <li>{@code keylog} —— 发起方先写握手帧（盐 + 加密的根密钥），接收方先读该帧；
 *       顺序反了必须阻塞或失败，不能静默出错误明文。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
class StreamCodecTest {

    /**
     * 协议选择：空类型回落 aes-gcm、未知类型报错、注册表包含两种流式实现。
     */
    @Test
    void buildStreamSelectsProtocolAndRegistersStreamCodecs() {
        assertTrue(StreamCodec.buildStream(null, "k") instanceof AesGcmStreamCodec,
                "空类型必须回落 aes-gcm");
        assertTrue(StreamCodec.buildStream("  ", "k") instanceof AesGcmStreamCodec,
                "空白类型必须回落 aes-gcm");
        assertTrue(StreamCodec.buildStream("AES-GCM", "k") instanceof AesGcmStreamCodec,
                "类型名必须大小写不敏感");

        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> StreamCodec.buildStream("no-such-stream", "k"));
        assertTrue(unknown.getMessage().contains("no-such-stream"),
                "错误信息必须带出未知类型，实际: " + unknown.getMessage());

        Set<String> names = ServiceProvider.of(StreamCodec.class).getExtensions();
        assertTrue(names.contains("AES-GCM"), "注册表必须含 AES-GCM，实际 " + names);
        assertTrue(names.contains("KEYLOG"), "注册表必须含 KEYLOG，实际 " + names);
        assertFalse(names.isEmpty());
    }

    /**
     * 流式实现同时保留 {@link Codec} 的字符串能力，且它与流式通道结果可互通。
     */
    @Test
    void streamCodecKeepsStringApiConsistentWithStream() throws Exception {
        StreamCodec codec = StreamCodec.buildStream("aes-gcm", "shared-secret");
        String plain = "流式与字符串口径一致";

        String hex = codec.encodeHex(plain);
        assertNotNull(hex);
        assertEquals(plain, codec.decodeHex(hex));

        OutputStream sink = new ByteArrayOutputStream();
        try (OutputStream encrypting = codec.open(ByteArrayInputStream.nullInputStream(), sink, true).out()) {
            encrypting.write(plain.getBytes(StandardCharsets.UTF_8));
        }
        byte[] cipher = ((ByteArrayOutputStream) sink).toByteArray();
        assertTrue(cipher.length > 0, "流式加密必须产出字节");

        try (InputStream decrypting = codec.open(new ByteArrayInputStream(cipher),
                OutputStream.nullOutputStream(), false).in()) {
            assertArrayEquals(plain.getBytes(StandardCharsets.UTF_8), decrypting.readAllBytes(),
                    "流式往返必须还原原文");
        }
    }

    /**
     * aes-gcm：同一明文两次加密因随机 IV 不同而不同，但都能解回；篡改必须失败。
     */
    @Test
    void aesGcmStreamUsesFreshIvAndDetectsTampering() {
        StreamCodec codec = StreamCodec.buildStream("aes-gcm", "stream-key");
        String plain = "同一明文";

        String first = codec.encodeHex(plain);
        String second = codec.encodeHex(plain);
        assertNotEquals(first, second, "每次加密必须使用新的 IV");
        assertEquals(plain, codec.decodeHex(first));
        assertEquals(plain, codec.decodeHex(second));

        byte[] raw = Hex.decodeHex(first);
        raw[raw.length - 1] ^= 0x01;
        String tampered = Hex.encodeHexString(raw);
        assertThrows(Exception.class, () -> codec.decodeHex(tampered),
                "篡改密文必须失败而不是返回错误明文");
    }

    /**
     * keylog 流式握手：发起方写帧、接收方读帧，双向都能还原；与 aes-gcm 不同，它需要一对密钥。
     */
    @Test
    void keylogStreamPerformsHandshakeAndTransfersBothWays() throws Exception {
        String[] pair = KeyLogCodec.generateKeyPair();
        String pin = KeyLogCodec.fingerprint(pair[0]);
        StreamCodec client = StreamCodec.buildStream("keylog", "client:" + pair[0] + "#" + pin);
        StreamCodec server = StreamCodec.buildStream("keylog", "server:" + pair[1]);

        byte[] fromClient = "客户端上行".getBytes(StandardCharsets.UTF_8);
        byte[] fromServer = "服务端下行".getBytes(StandardCharsets.UTF_8);

        // 双向各一条管道：c2s = 客户端→服务端，s2c = 服务端→客户端。
        // 读用 readNBytes(长度) 而不是 readAllBytes()：管道写端不关时后者会等 EOF 永久阻塞。
        PipedOutputStream c2sOut = new PipedOutputStream();
        PipedInputStream c2sIn = new PipedInputStream(c2sOut, 64 * 1024);
        PipedOutputStream s2cOut = new PipedOutputStream();
        PipedInputStream s2cIn = new PipedInputStream(s2cOut, 64 * 1024);

        // 发起方 open 时先把握手帧写进 c2s，接收方从 c2s 读该帧
        StreamCodec.Streams clientStreams = client.open(s2cIn, c2sOut, true);
        StreamCodec.Streams serverStreams = server.open(c2sIn, s2cOut, false);

        try (OutputStream clientWrite = clientStreams.out()) {
            clientWrite.write(fromClient);
            clientWrite.flush();
            assertArrayEquals(fromClient, serverStreams.in().readNBytes(fromClient.length),
                    "服务端必须能读回客户端明文");
        }

        try (OutputStream serverWrite = serverStreams.out()) {
            serverWrite.write(fromServer);
            serverWrite.flush();
            assertArrayEquals(fromServer, clientStreams.in().readNBytes(fromServer.length),
                    "客户端必须能读回服务端明文");
        }
    }

    /**
     * keylog 流式：接收方拿到被篡改/截断的握手帧必须显式失败，不能返回空流当成功。
     */
    @Test
    void keylogStreamRejectsBrokenHandshakeFrame() {
        String[] pair = KeyLogCodec.generateKeyPair();
        StreamCodec server = StreamCodec.buildStream("keylog", "server:" + pair[1]);

        assertThrows(Exception.class,
                () -> server.open(new ByteArrayInputStream(new byte[]{1, 2, 3}),
                        OutputStream.nullOutputStream(), false),
                "残缺握手帧必须失败");

        assertThrows(Exception.class,
                () -> server.open(InputStream.nullInputStream(),
                        OutputStream.nullOutputStream(), false),
                "空握手帧必须失败");
    }

    /**
     * 密钥缺失与空密钥：必须在 open 前显式报错，不能产出未加解密的流。
     */
    @Test
    void missingKeyIsRejectedBeforeAnyStreamIsProduced() {
        AesGcmStreamCodec aes = new AesGcmStreamCodec();
        assertThrows(IllegalArgumentException.class, () -> aes.key("  "), "空密钥必须拒绝");
        assertThrows(IllegalStateException.class,
                () -> aes.open(InputStream.nullInputStream(), OutputStream.nullOutputStream(), true),
                "未绑定密钥时 open 必须失败");

        KeyLogStreamCodec keylog = new KeyLogStreamCodec();
        assertThrows(IllegalStateException.class,
                () -> keylog.open(InputStream.nullInputStream(), OutputStream.nullOutputStream(), false),
                "未绑定密钥时 keylog open 必须失败");
    }

    /**
     * 大报文与空报文：流式语义必须能处理零长度与跨多个内部块的数据。
     *
     * @throws Exception 流异常
     */
    @Test
    void streamHandlesEmptyAndLargePayloads() throws Exception {
        StreamCodec codec = StreamCodec.buildStream("aes-gcm", "bulk-key");

        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (OutputStream encrypting = codec.open(ByteArrayInputStream.nullInputStream(), sink, true).out()) {
            encrypting.write(new byte[0]);
        }
        byte[] emptyCipher = sink.toByteArray();
        try (InputStream decrypting = codec.open(new ByteArrayInputStream(emptyCipher),
                OutputStream.nullOutputStream(), false).in()) {
            assertEquals(0, decrypting.readAllBytes().length, "空报文必须还原为空");
        }

        byte[] big = new byte[256 * 1024];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i % 251);
        }
        ByteArrayOutputStream bigSink = new ByteArrayOutputStream();
        try (OutputStream encrypting = codec.open(ByteArrayInputStream.nullInputStream(), bigSink, true).out()) {
            encrypting.write(big);
        }
        byte[] bigCipher = bigSink.toByteArray();
        try (InputStream decrypting = codec.open(new ByteArrayInputStream(bigCipher),
                OutputStream.nullOutputStream(), false).in()) {
            assertArrayEquals(big, decrypting.readAllBytes(), "大报文必须逐字节还原");
        }
    }

    /**
     * 类型清单自检：{@code StreamCodec} 的注册项必须是 {@link Codec} 的子集口径一致（同名同实现）。
     */
    @Test
    void streamCodecsShareNamesWithCodecRegistry() {
        Set<String> codecNames = ServiceProvider.of(Codec.class).getExtensions();
        Set<String> streamNames = ServiceProvider.of(StreamCodec.class).getExtensions();

        assertTrue(codecNames.containsAll(streamNames),
                "流式实现必须同时登记在 Codec 注册表，codec=" + codecNames + " stream=" + streamNames);
        for (String name : Arrays.asList("AES-GCM", "KEYLOG")) {
            StreamCodec viaStream = ServiceProvider.of(StreamCodec.class).getExtension(name);
            assertNotNull(viaStream, "StreamCodec 必须能取到 " + name);
        }
        // aes-gcm 名下有两个实现：Codec 用 AesGcmCodec（字符串帧），StreamCodec 用
        // AesGcmStreamCodec（字节流），同名分流是设计——字符串与流式各自最优
        assertTrue(ServiceProvider.of(StreamCodec.class).getExtension("aes-gcm")
                instanceof AesGcmStreamCodec);
        assertTrue(ServiceProvider.of(Codec.class).getExtension("aes-gcm")
                instanceof AesGcmCodec);
    }
}
