package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.lang.cmd.CmdExecutor;
import com.chua.common.support.lang.cmd.CmdExecutors;
import com.chua.common.support.lang.cmd.CmdOptions;
import com.chua.common.support.lang.cmd.CmdOutputLine;
import com.chua.common.support.lang.cmd.CmdResult;
import com.chua.common.support.lang.cmd.CmdSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Owns one native Agent process and its complete streaming lifetime.
 *
 * <p>Arguments are never passed through a shell or logged. Credentials only enter
 * the child environment. Parent authentication and hook variables are excluded.</p>
 *
 * <p>Process ownership is delegated to {@link CmdExecutor} sessions: startup, bounded
 * replay, live line push, deadline enforcement and tree termination belong to the
 * command SPI. This class only maps the native JSON protocol, enforces its own
 * stream limits and preserves credential isolation.</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
final class CliAgentProcess implements AutoCloseable {

    /** Maximum native JSON line length. */
    private static final int MAX_LINE_CHARS = 2 * 1024 * 1024;

    /** Maximum native protocol traffic per invocation. */
    private static final long MAX_STREAM_CHARS = 64L * 1024 * 1024;

    /** Maximum event count, including events without output. */
    private static final int MAX_LINES = 100_000;

    /** Non-authentication parent environment needed for native executables. */
    private static final Set<String> INHERITED_ENVIRONMENT = Set.of(
            "PATH", "PATHEXT", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "APPDATA", "LOCALAPPDATA",
            "USERPROFILE", "HOME", "HOMEDRIVE", "HOMEPATH", "LANG", "LC_ALL", "LC_CTYPE", "TZ",
            "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY", "SSL_CERT_FILE", "SSL_CERT_DIR",
            "NODE_EXTRA_CA_CERTS", "PROGRAMDATA", "PROGRAMFILES", "PROGRAMFILES(X86)");

    /** Active command session, set immediately after startup. */
    private final AtomicReference<CmdSession> session = new AtomicReference<>();

    /** Cancellation can arrive before process creation. */
    private final AtomicBoolean cancelled = new AtomicBoolean();

    /** Whether the execution has left its blocking wait. */
    private final AtomicBoolean finished = new AtomicBoolean();

    /** Timeout is distinct from user cancellation. */
    private final AtomicBoolean timedOut = new AtomicBoolean();

    /** Protocol or limit failure raised by the line consumer. */
    private final AtomicReference<RuntimeException> protocolFailure = new AtomicReference<>();

    /** Combined stdout and stderr characters. */
    private final AtomicLong streamChars = new AtomicLong();

    /** Published line count. */
    private final AtomicInteger streamLines = new AtomicInteger();

    /** Sanitized native startup/authentication diagnosis, never raw stderr. */
    private final AtomicReference<String> diagnostic = new AtomicReference<>();

    /**
     * Starts and consumes one native invocation.
     *
     * @param command native executable and individual arguments
     * @param environment child-only authentication and configuration
     * @param workspace required working directory
     * @param input prompt written over stdin
     * @param timeoutMillis overall execution deadline
     * @param cancellation external cancellation signal
     * @param onLine native JSON line receiver
     * @return native exit code
     * @throws IOException process or pipe failure
     * @throws InterruptedException current thread interruption
     * @throws TimeoutException execution exceeded its deadline
     */
    int execute(List<String> command, Map<String, String> environment, Path workspace,
                String input, long timeoutMillis, BooleanSupplier cancellation,
                Consumer<String> onLine) throws IOException, InterruptedException, TimeoutException {
        checkCancellation(cancellation);
        CmdExecutor commands = CmdExecutors.getExecutor();
        if (!commands.supportsSession()) {
            throw new IOException("The configured command executor does not support sessions");
        }
        if (!commands.supportsTreeTermination()) {
            throw new IOException("The configured command executor cannot terminate the native CLI tree");
        }
        CmdOptions options = CmdOptions.none()
                .withTimeout(timeoutMillis)
                .withWorkingDirectory(workspace.toFile())
                .withEnvironment(childEnvironment(environment))
                .withStdin(input + "\n")
                .withCharset(StandardCharsets.UTF_8)
                .withMaxLineChars(MAX_LINE_CHARS)
                // Diagnostics may contain credentials echoed by a native CLI.
                // Consume live events, retaining no raw replay in the session.
                .withOutputLimits(200, 2000)
                .withEnvironmentInheritance(false);
        CmdSession started;
        try {
            started = commands.open(command.toArray(String[]::new), options,
                    line -> accept(line, onLine));
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new IOException("Native CLI could not start", e);
        }
        session.set(started);
        if (protocolFailure.get() != null) {
            // A very fast child may publish before open() returns its session.
            started.close(true);
        }
        if (cancelled.get() || cancellation.getAsBoolean()) {
            cancel();
        }
        Thread watcher = Thread.startVirtualThread(() -> watch(started, cancellation));
        try {
            started.await();
            CmdResult result = started.toResult();
            if (result != null) {
                timedOut.compareAndSet(false, result.isTimeout());
            }
            checkCancellation(cancellation);
            RuntimeException protocol = protocolFailure.get();
            if (protocol != null) {
                throw new IllegalStateException(protocol.getMessage());
            }
            if (result == null) {
                throw new IllegalStateException("Native CLI ended without a result");
            }
            if (result.getThrowable() != null) {
                throw new IOException("Native CLI could not start or complete its stream", result.getThrowable());
            }
            return result.getExitCode();
        } catch (CancellationException | TimeoutException e) {
            throw e;
        } catch (RuntimeException e) {
            checkCancellation(cancellation);
            RuntimeException protocol = protocolFailure.get();
            if (protocol != null) {
                throw new IllegalStateException(protocol.getMessage());
            }
            throw new IOException("Native CLI stream could not be read", e);
        } finally {
            finished.set(true);
            started.close(true);
            watcher.interrupt();
        }
    }

    /**
     * Builds the minimal child environment: allowlisted parent variables plus
     * the channel credential overlay. Everything else is dropped before startup.
     *
     * @param environment child-only authentication and configuration
     * @return complete child environment
     */
    private static Map<String, String> childEnvironment(Map<String, String> environment) {
        Map<String, String> result = new LinkedHashMap<>();
        System.getenv().forEach((key, value) -> {
            if (INHERITED_ENVIRONMENT.contains(key.toUpperCase(Locale.ROOT))) {
                result.put(key, value);
            }
        });
        result.putAll(environment);
        return result;
    }

    /**
     * Session listener: isolates protocol failures from the command SPI, which
     * deliberately does not let a listener exception break pipe reading.
     *
     * @param line command output line
     * @param onLine protocol line receiver
     */
    private void accept(CmdOutputLine line, Consumer<String> onLine) {
        try {
            handle(line, onLine);
        } catch (RuntimeException failure) {
            if (protocolFailure.compareAndSet(null, failure)) {
                CmdSession running = session.get();
                if (running != null) {
                    running.close(true);
                }
            }
        }
    }

    /**
     * Maps one line and enforces the native stream limits.
     *
     * @param line command output line
     * @param onLine protocol line receiver
     */
    private void handle(CmdOutputLine line, Consumer<String> onLine) {
        String text = line.text();
        long total = streamChars.addAndGet(text.length());
        int count = streamLines.incrementAndGet();
        if (text.length() > MAX_LINE_CHARS || total > MAX_STREAM_CHARS || count > MAX_LINES) {
            throw new IllegalStateException("Native CLI protocol output exceeded its limit");
        }
        if (line.stderr()) {
            diagnose(text);
            return;
        }
        if (!text.isBlank()) {
            onLine.accept(text);
        }
    }

    /**
     * Polls cancellation even when the CLI has not produced output.
     *
     * @param started owned session
     * @param cancellation external signal
     */
    private void watch(CmdSession started, BooleanSupplier cancellation) {
        try {
            while (!finished.get()) {
                if (cancelled.get() || cancellation.getAsBoolean()) {
                    started.close(true);
                    return;
                }
                Thread.sleep(100);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Drains diagnostics without retaining credentials echoed by a CLI.
     *
     * @param line one stderr line
     */
    private void diagnose(String line) {
        String chunk = line.toLowerCase(Locale.ROOT);
        if (chunk.contains("unknown option") || chunk.contains("unexpected argument")
                || chunk.contains("unrecognized option")) {
            diagnostic.set("The installed CLI version does not support the configured headless options");
        } else if (chunk.contains("unauthorized") || chunk.contains("invalid api key")
                || chunk.contains("authentication failed")) {
            diagnostic.set("The native CLI could not authenticate the configured channel");
        }
    }

    /** Stops the owned process and its tree. */
    void cancel() {
        cancelled.set(true);
        CmdSession running = session.get();
        if (running != null) {
            running.close(true);
        }
    }

    /**
     * Preserves timeout and cancellation semantics after a pipe is closed.
     *
     * @param external external cancellation signal
     * @throws TimeoutException deadline expired
     */
    private void checkCancellation(BooleanSupplier external) throws TimeoutException {
        if (timedOut.get()) {
            throw new TimeoutException("Native CLI execution timed out");
        }
        if (cancelled.get() || external.getAsBoolean()) {
            throw new CancellationException("Native CLI execution cancelled");
        }
    }

    /** Releases the owned process. */
    @Override
    public void close() {
        cancel();
    }

    /** @return sanitized native diagnosis, or null when no known failure matched */
    String diagnostic() {
        return diagnostic.get();
    }
}
