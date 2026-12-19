package com.chua.deeplearning.support.agent.cli;

import com.chua.common.support.ai.agent.AgentRuntimeStateProvider;
import com.chua.common.support.utils.PathContainment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-Agent native artifacts with in-memory session identifiers.
 *
 * <p>No platform mapping file or durable user-home policy is selected here.
 * Native files live in a uniquely owned temporary directory until the Agent is
 * closed. The host injects a different provider when persistence is required.</p>
 *
 * @author CH
 */
final class EphemeralCliRuntimeStateProvider implements AgentRuntimeStateProvider, AutoCloseable {

    /** Per-namespace identifiers, never serialized by this provider. */
    private final Map<String, String> sessions = new HashMap<>();

    /** Uniquely owned temporary root, initialized only for a native invocation. */
    private Path root;

    /** Parent checked before deleting the owned temporary root. */
    private Path temporaryParent;

    /** Closed providers cannot recreate artifacts. */
    private boolean closed;

    /** @param namespace opaque runtime key @return per-invocation state lease
     * @throws IOException temporary artifacts could not be created */
    @Override
    public synchronized State open(String namespace) throws IOException {
        AgentRuntimeStateProvider.requireNamespace(namespace);
        if (closed) {
            throw new IllegalStateException("Native runtime state is closed");
        }
        if (root == null) {
            temporaryParent = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
            root = Files.createTempDirectory(temporaryParent, "chua-agent-cli-").toAbsolutePath().normalize();
        }
        Path directory = PathContainment.requireUnaliased(root, root.resolve(namespace));
        Files.createDirectories(directory);
        return new State() {
            /** @return private native artifact directory */
            @Override
            public Path directory() { return directory; }

            /** @return in-memory native UUID */
            @Override
            public String loadSessionId() {
                synchronized (EphemeralCliRuntimeStateProvider.this) {
                    return sessions.get(namespace);
                }
            }

            /** @param sessionId successfully completed native UUID */
            @Override
            public void saveSessionId(String sessionId) {
                String canonical = AgentRuntimeStateProvider.requireSessionId(sessionId);
                synchronized (EphemeralCliRuntimeStateProvider.this) {
                    if (closed) {
                        throw new IllegalStateException("Native runtime state is closed");
                    }
                    if (canonical == null) {
                        sessions.remove(namespace);
                    }
                    else {
                        sessions.put(namespace, canonical);
                    }
                }
            }
        };
    }

    /**
     * Deletes only this instance's checked temporary artifact tree.
     *
     * <p>Symbolic links are deleted as links; traversal never follows them.</p>
     *
     * @throws IOException owned artifacts could not be removed
     */
    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        sessions.clear();
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (temporaryParent == null || root.equals(temporaryParent) || !root.getParent().equals(temporaryParent)
                || !root.getFileName().toString().startsWith("chua-agent-cli-")
                || Files.isSymbolicLink(root)) {
            throw new IOException("Native temporary state root failed ownership validation");
        }
        PathContainment.requireUnaliased(temporaryParent, root);
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Path normalized = path.toAbsolutePath().normalize();
                if (!normalized.startsWith(root)) {
                    throw new IOException("Native temporary artifact escaped its owned root");
                }
                Files.deleteIfExists(normalized);
            }
        }
    }
}
