package com.chua.common.support.network.nftp;

import com.chua.common.support.network.ProtocolType;
import com.chua.common.support.network.server.AbstractServer;
import com.chua.common.support.network.server.Server;
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.utils.PathContainment;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Self-hosted NFTP/1 server: framed file operations plus real-time change events. */
@Slf4j
@Getter
public class NftpServer extends AbstractServer {

    private final NftpConfig config;
    private final CopyOnWriteArrayList<NftpChangeListener> listeners = new CopyOnWriteArrayList<>();
    private final Map<Socket, DataOutputStream> subscribers = new ConcurrentHashMap<>();
    private volatile ServerSocket serverSocket;
    private volatile Thread acceptThread;

    public NftpServer() {
        this(NftpConfig.defaults());
    }

    public NftpServer(NftpConfig config) {
        super(new ServerSetting());
        this.config = config;
        getSetting().setHost(config.host());
        getSetting().setPort(config.port());
        if (!config.rootDirectory().exists() && !config.rootDirectory().mkdirs()) {
            throw new IllegalStateException("NFTP 根目录创建失败: " + config.rootDirectory());
        }
    }

    public NftpServer(ServerSetting setting) {
        this(new NftpConfig(setting.getHost(), setting.getPort(), new java.io.File("nftp-home"), ""));
    }

    public NftpServer addChangeListener(NftpChangeListener listener) {
        if (listener != null) listeners.add(listener);
        return this;
    }

    @Override
    protected void doStart() {
        try {
            serverSocket = new ServerSocket(config.port(), getSetting().resolveBacklog(128),
                    java.net.InetAddress.getByName(config.host()));
            getSetting().setPort(serverSocket.getLocalPort());
            acceptThread = Thread.ofPlatform().daemon().name("nftp-accept").start(this::acceptLoop);
        } catch (IOException error) {
            throw new IllegalStateException("NFTP 启动失败", error);
        }
    }

    @Override
    protected void doStop() {
        subscribers.clear();
        if (serverSocket != null) try { serverSocket.close(); } catch (IOException ignored) { }
        if (acceptThread != null) acceptThread.interrupt();
    }

    @Override
    public ProtocolType getProtocolType() { return ProtocolType.NFTP; }

    @Override
    public int getPort() { return getSetting().getPort(); }

    private void acceptLoop() {
        while (serverSocket != null && !serverSocket.isClosed()) {
            try {
                Socket socket = serverSocket.accept();
                Thread.ofVirtual().name("nftp-session").start(() -> handle(socket));
            } catch (IOException error) {
                if (serverSocket != null && !serverSocket.isClosed()) log.debug("NFTP accept failed", error);
            }
        }
    }

    private void handle(Socket socket) {
        try (socket; DataInputStream input = new DataInputStream(socket.getInputStream());
             DataOutputStream output = new DataOutputStream(socket.getOutputStream())) {
            while (true) {
                NftpProtocol.Frame frame = NftpProtocol.readFrame(input);
                if (frame == null || frame.type() == NftpProtocol.CLOSE) return;
                if (frame.type() != NftpProtocol.REQUEST) continue;
                handleRequest(socket, output, frame);
            }
        } catch (IOException error) {
            log.debug("NFTP session closed: {}", error.getMessage());
        } finally {
            subscribers.remove(socket);
        }
    }

    private void handleRequest(Socket socket, DataOutputStream output, NftpProtocol.Frame frame) throws IOException {
        DataInputStream input = new DataInputStream(new java.io.ByteArrayInputStream(frame.payload()));
        String token = NftpProtocol.readString(input);
        if (!config.accessToken().isBlank() && !config.accessToken().equals(token)) {
            response(output, frame.requestId(), 403, "鉴权失败", new byte[0]);
            return;
        }
        NftpProtocol.Operation operation = NftpProtocol.Operation.values()[input.readUnsignedByte()];
        String path = NftpProtocol.readString(input);
        Path target = PathContainment.requireWithin(config.rootDirectory().toPath(),
                config.rootDirectory().toPath().resolve(stripRoot(path)));
        switch (operation) {
            case LIST -> response(output, frame.requestId(), 200, "ok", list(target).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            case STAT -> response(output, frame.requestId(), 200, Files.exists(target) ? "exists" : "missing", new byte[0]);
            case READ -> read(output, frame.requestId(), target, input.readLong());
            case WRITE -> write(output, frame.requestId(), target, input.readLong(), input.readNBytes(input.readInt()));
            case MKDIR -> { Files.createDirectories(target); changed("DIRECTORY_CREATED", path, null); response(output, frame.requestId(), 200, "ok", new byte[0]); }
            case DELETE -> { Files.deleteIfExists(target); changed("DELETED", path, null); response(output, frame.requestId(), 200, "ok", new byte[0]); }
            case MOVE -> { String destination = NftpProtocol.readString(input); Path to = PathContainment.requireWithin(config.rootDirectory().toPath(), config.rootDirectory().toPath().resolve(stripRoot(destination))); Files.move(target, to); changed("MOVED", destination, path); response(output, frame.requestId(), 200, "ok", new byte[0]); }
            case SUBSCRIBE -> {
                subscribers.put(socket, output);
                response(output, frame.requestId(), 200, "subscribed", new byte[0]);
            }
        }
    }

    private void read(DataOutputStream output, long id, Path target, long offset) throws IOException {
        byte[] data = Files.readAllBytes(target);
        int start = (int) Math.min(Math.max(0, offset), data.length);
        response(output, id, 200, "ok", java.util.Arrays.copyOfRange(data, start, data.length));
    }

    private void write(DataOutputStream output, long id, Path target, long offset, byte[] data) throws IOException {
        Files.createDirectories(target.getParent());
        try (var channel = java.nio.channels.FileChannel.open(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            channel.position(Math.max(0, offset)); channel.write(java.nio.ByteBuffer.wrap(data));
        }
        changed(Files.size(target) == data.length ? "FILE_CREATED" : "FILE_MODIFIED", "/" + config.rootDirectory().toPath().relativize(target).toString().replace('\\','/'), null);
        response(output, id, 200, "ok", new byte[0]);
    }

    private void changed(String type, String path, String previous) {
        NftpChangeEvent event = new NftpChangeEvent(type, path, previous, Instant.now());
        listeners.forEach(l -> { try { l.onChange(event); } catch (RuntimeException ignored) { } });
        byte[] payload = (type + " " + path + (previous == null ? "" : " " + previous)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        subscribers.forEach((socket, output) -> {
            try {
                synchronized (output) {
                    NftpProtocol.writeFrame(output, new NftpProtocol.Frame(NftpProtocol.EVENT, 0, payload));
                }
            } catch (IOException e) {
                subscribers.remove(socket);
            }
        });
    }

    private static String list(Path path) throws IOException { return Files.list(path).map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.joining("\n")); }
    private static String stripRoot(String path) { return path == null ? "" : path.replaceFirst("^/+", ""); }
    private static void response(DataOutputStream out, long id, int status, String message, byte[] data) throws IOException {
        var b = new java.io.ByteArrayOutputStream();
        var d = new DataOutputStream(b);
        d.writeInt(status);
        NftpProtocol.writeString(d, message);
        d.writeInt(data.length);
        d.write(data);
        synchronized (out) {
            NftpProtocol.writeFrame(out, new NftpProtocol.Frame(NftpProtocol.RESPONSE, id, b.toByteArray()));
        }
    }
}
