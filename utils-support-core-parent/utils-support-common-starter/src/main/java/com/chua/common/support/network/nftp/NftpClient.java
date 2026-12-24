package com.chua.common.support.network.nftp;

import com.chua.common.support.network.client.Client;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * JDK-only NFTP/1 client with offset reads/writes and server event subscription.
 *
 * <p>连接只允许一个读线程：所有 {@code RESPONSE} 帧按 {@code requestId} 分发给等待中的请求，
 * {@code EVENT} 帧分发给订阅回调，避免事件线程与请求线程并发读取同一输入流造成帧错位。</p>
 */
public class NftpClient implements Client {

    /** 单请求等待上限（毫秒）。 */
    private static final long REQUEST_TIMEOUT_MILLIS = 30_000L;

    private final String host;
    private final int port;
    private final String token;
    private Socket socket;
    private DataInputStream input;
    private DataOutputStream output;
    private final AtomicLong requestIds = new AtomicLong();
    private final Map<Long, CompletableFuture<NftpProtocol.Frame>> pending = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private volatile Consumer<NftpChangeEvent> listener;
    private volatile Thread readerThread;

    public NftpClient(String host, int port, String token) {
        this.host = host;
        this.port = port;
        this.token = token == null ? "" : token;
    }

    public static NftpClient create(String host, int port) {
        return new NftpClient(host, port, "");
    }

    @Override
    public synchronized NftpClient connect() {
        try {
            socket = new Socket(host, port);
            input = new DataInputStream(socket.getInputStream());
            output = new DataOutputStream(socket.getOutputStream());
            readerThread = Thread.ofVirtual().name("nftp-reader").start(this::readLoop);
            return this;
        } catch (IOException e) {
            throw new IllegalStateException("NFTP 连接失败", e);
        }
    }

    @Override
    public synchronized NftpClient disconnect() {
        close();
        return this;
    }

    @Override
    public boolean isConnected() {
        return socket != null && socket.isConnected() && !socket.isClosed();
    }

    @Override
    public synchronized void close() {
        Thread reader = readerThread;
        if (reader != null) {
            reader.interrupt();
        }
        try {
            if (output != null) {
                synchronized (writeLock) {
                    NftpProtocol.writeFrame(output, new NftpProtocol.Frame(NftpProtocol.CLOSE, 0, new byte[0]));
                }
            }
        } catch (Exception ignored) {
            // 连接已断开时忽略关闭帧写失败
        }
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
            // 关闭失败不影响释放引用
        }
        failPending(new IOException("NFTP 连接已关闭"));
        socket = null;
        readerThread = null;
    }

    public String list(String path) {
        return new String(requestBytes(NftpProtocol.Operation.LIST, path, 0, new byte[0], null),
                StandardCharsets.UTF_8);
    }

    public byte[] read(String path, long offset) {
        return requestBytes(NftpProtocol.Operation.READ, path, offset, new byte[0], null);
    }

    public void write(String path, long offset, byte[] data) {
        requestBytes(NftpProtocol.Operation.WRITE, path, offset, data, null);
    }

    public void upload(String path, long offset, Path file) throws IOException {
        write(path, offset, Files.readAllBytes(file));
    }

    public void mkdir(String path) {
        requestBytes(NftpProtocol.Operation.MKDIR, path, 0, new byte[0], null);
    }

    public void delete(String path) {
        requestBytes(NftpProtocol.Operation.DELETE, path, 0, new byte[0], null);
    }

    public void move(String path, String destination) {
        requestBytes(NftpProtocol.Operation.MOVE, path, 0, new byte[0], destination);
    }

    public void subscribe(Consumer<NftpChangeEvent> listener) {
        this.listener = listener;
        requestBytes(NftpProtocol.Operation.SUBSCRIBE, "/", 0, new byte[0], null);
    }

    /**
     * 单读线程：响应帧按 requestId 完成对应请求，事件帧交给订阅回调。
     */
    private void readLoop() {
        try {
            while (isConnected()) {
                NftpProtocol.Frame frame = NftpProtocol.readFrame(input);
                if (frame == null) {
                    break;
                }
                if (frame.type() == NftpProtocol.EVENT) {
                    deliverEvent(frame);
                } else {
                    CompletableFuture<NftpProtocol.Frame> future = pending.remove(frame.requestId());
                    if (future != null) {
                        future.complete(frame);
                    }
                }
            }
        } catch (IOException ignored) {
            // 连接关闭或对端断开：下面统一失败未完成请求
        } finally {
            failPending(new IOException("NFTP 连接已断开"));
        }
    }

    private void deliverEvent(NftpProtocol.Frame frame) {
        Consumer<NftpChangeEvent> current = listener;
        if (current == null) {
            return;
        }
        String[] parts = new String(frame.payload(), StandardCharsets.UTF_8).split(" ", 3);
        String previous = parts.length > 2 && !parts[2].isEmpty() ? parts[2] : null;
        try {
            current.accept(new NftpChangeEvent(parts[0], parts.length > 1 ? parts[1] : "/", previous, Instant.now()));
        } catch (RuntimeException ignored) {
            // 订阅回调异常不影响读线程继续收帧
        }
    }

    private void failPending(IOException error) {
        for (Map.Entry<Long, CompletableFuture<NftpProtocol.Frame>> entry : pending.entrySet()) {
            CompletableFuture<NftpProtocol.Frame> future = pending.remove(entry.getKey());
            if (future != null) {
                future.completeExceptionally(error);
            }
        }
    }

    private byte[] requestBytes(NftpProtocol.Operation op, String path, long offset, byte[] data, String destination) {
        long id = requestIds.incrementAndGet();
        CompletableFuture<NftpProtocol.Frame> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(body);
            NftpProtocol.writeString(d, token);
            d.writeByte(op.ordinal());
            NftpProtocol.writeString(d, path);
            if (op == NftpProtocol.Operation.READ || op == NftpProtocol.Operation.WRITE) {
                d.writeLong(offset);
            }
            if (op == NftpProtocol.Operation.WRITE) {
                d.writeInt(data.length);
                d.write(data);
            }
            if (op == NftpProtocol.Operation.MOVE) {
                NftpProtocol.writeString(d, destination);
            }
            synchronized (writeLock) {
                if (output == null) {
                    throw new IOException("NFTP 未连接");
                }
                NftpProtocol.writeFrame(output, new NftpProtocol.Frame(NftpProtocol.REQUEST, id, body.toByteArray()));
            }
            NftpProtocol.Frame response = future.get(REQUEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            DataInputStream r = new DataInputStream(new ByteArrayInputStream(response.payload()));
            int status = r.readInt();
            String message = NftpProtocol.readString(r);
            int length = r.readInt();
            byte[] result = r.readNBytes(length);
            if (status >= 400) {
                throw new IllegalStateException("NFTP 请求失败: " + status + " " + message);
            }
            return result;
        } catch (IOException e) {
            throw new IllegalStateException("NFTP 请求失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("NFTP 请求被中断", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("NFTP 请求失败", e.getCause());
        } catch (TimeoutException e) {
            throw new IllegalStateException("NFTP 请求超时", e);
        } finally {
            pending.remove(id);
        }
    }
}
