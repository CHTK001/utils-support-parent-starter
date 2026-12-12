package com.chua.common.support.ai.agent;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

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

        /**
         * Acquires an exclusive runtime resource for this state namespace.
         *
         * <p>The default owns a fresh resource and closes it with the lease. A host
         * may retain the resource between invocations when the borrower marks a
         * pending request with {@link Resource#retain()}. Retention, capacity and expiry remain host policy. Keys
         * must include configuration identity and must never contain credentials.</p>
         *
         * @param key opaque resource and configuration identity
         * @param type expected resource type
         * @param factory creates the resource when no retained instance exists
         * @param <T> resource type
         * @return exclusive resource lease; close before closing this state
         * @throws IOException resource acquisition failed
         */
        default <T extends AutoCloseable> Resource<T> acquireResource(
                String key, Class<T> type, ResourceFactory<T> factory) throws IOException {
            requireNamespace(key);
            Objects.requireNonNull(type, "Runtime resource type");
            T value = type.cast(Objects.requireNonNull(factory.create(), "Runtime resource"));
            AtomicBoolean released = new AtomicBoolean();
            return new Resource<>() {
                @Override
                public T value() {
                    if (released.get()) {
                        throw new IllegalStateException("Runtime resource lease is closed");
                    }
                    return value;
                }

                @Override
                public void close() throws IOException {
                    if (!released.compareAndSet(false, true)) {
                        return;
                    }
                    try {
                        value.close();
                    } catch (IOException failure) {
                        throw failure;
                    } catch (Exception failure) {
                        throw new IOException("Native runtime resource could not be closed", failure);
                    }
                }
            };
        }

        /** Releases invocation resources without assuming retention ownership. */
        @Override
        default void close() throws IOException {
        }
    }

    /** Creates an unshared native runtime resource without selecting retention policy. */
    @FunctionalInterface
    interface ResourceFactory<T extends AutoCloseable> {
        /** @return newly owned resource @throws IOException resource could not be created */
        T create() throws IOException;
    }

    /** Exclusive native resource lease; closing it follows the supplying host's policy. */
    interface Resource<T extends AutoCloseable> extends AutoCloseable {
        /** @return resource while this lease remains open */
        T value();

        /**
         * Requests host retention for a pending native approval or question.
         * Default invocation ownership ignores this request. A new borrower must
         * request retention again; successful and failed turns release normally.
         */
        default void retain() { }

        /** @throws IOException resource could not be released */
        @Override
        void close() throws IOException;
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
        if (sessionId == null) {
            return null;
        }
        if (!sessionId.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("Native CLI session mapping is invalid");
        }
        return java.util.UUID.fromString(sessionId).toString();
    }
}
