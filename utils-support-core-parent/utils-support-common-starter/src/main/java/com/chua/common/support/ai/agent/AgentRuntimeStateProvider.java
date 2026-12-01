package com.chua.common.support.ai.agent;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Host-supplied state for an external Agent runtime.
 *
 * <p>The host owns retention, storage location and native-session persistence.
 * An Agent borrows this provider and closes only each acquired state lease.
 * Native runtime files may be required alongside the session identifier to resume
 * a conversation; a session UUID alone is not a portable conversation snapshot.</p>
 *
 * @author CH
 */
public interface AgentRuntimeStateProvider {

    /**
     * Opens a state namespace without selecting a global previous conversation.
     *
     * @param namespace opaque, non-secret runtime namespace
     * @return state lease for this invocation
     * @throws IOException state could not be accessed
     */
    State open(String namespace) throws IOException;

    /** State lease; closing the lease does not close its provider. */
    interface State extends AutoCloseable {

        /** @return private directory available to the native runtime */
        Path directory();

        /** @return successful native session UUID, or null for a new conversation
         * @throws IOException state could not be read */
        String loadSessionId() throws IOException;

        /**
         * Saves a native session only after a successfully completed invocation.
         *
         * @param sessionId validated native UUID
         * @throws IOException state could not be saved
         */
        void saveSessionId(String sessionId) throws IOException;

        /** Releases invocation resources without assuming retention ownership. */
        @Override
        default void close() throws IOException {
        }
    }

    /**
     * Rejects path fragments in an opaque namespace.
     *
     * @param namespace opaque namespace
     * @return validated namespace
     */
    static String requireNamespace(String namespace) {
        if (namespace == null || !namespace.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("Native runtime namespace is invalid");
        }
        return namespace;
    }

    /**
     * Validates the UUID exchanged with a native CLI without accepting paths.
     *
     * @param sessionId native UUID, or null for a new conversation
     * @return canonical UUID, or null
     */
    static String requireSessionId(String sessionId) {
        if (sessionId == null) return null;
        if (!sessionId.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("Native CLI session mapping is invalid");
        }
        return java.util.UUID.fromString(sessionId).toString();
    }
}
