package com.chua.common.support.ai.chat;

import com.chua.common.support.proxy.ProxyProvider;
import com.chua.common.support.reflection.ReflectUtils;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** Adds shared admission to every chat entry point while preserving the delegate's fluent API. */
public final class ConcurrentChatClient {
    private final ChatClient delegate;
    private final CallConcurrency state;
    private final IntSupplier limit;
    private final Set<ChatCall> calls = ConcurrentHashMap.newKeySet();
    /** Admission workers are owned even before a permit exists. */
    private final Set<Thread> admissions = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile long waitMillis = 2000;

    private ConcurrentChatClient(ChatClient delegate, CallConcurrency state, IntSupplier limit) {
        this.delegate = delegate;
        this.state = state;
        this.limit = limit;
    }

    /** @param client owned delegate @param state shared admission state @param limit live limit resolver @return decorator */
    public static ChatClient wrap(ChatClient client, CallConcurrency state, IntSupplier limit) {
        ConcurrentChatClient owner = new ConcurrentChatClient(client, state, limit);
        return ProxyProvider.of(ChatClient.class).target(client).tryAsm(false).tryJavassist(false)
                .enableAnnotationScan(false).enableArround(false)
                .methodIntercept((target, method, args, proxy) -> {
                    String name = method.getName();
                    if ("concurrencyWaitMillis".equals(name)) {
                        owner.waitMillis = Math.min(2000, Math.max(0, ((Number) args[0]).longValue()));
                        return proxy;
                    }
                    if ("openCall".equals(name)) return owner.openExternal();
                    if ("cancel".equals(name) || "close".equals(name)) {
                        if ("close".equals(name)) owner.closed.set(true);
                        owner.admissions.forEach(Thread::interrupt);
                        owner.calls.forEach(ChatCall::cancel);
                        if ("close".equals(name)) client.close(); else client.cancel();
                        return null;
                    }
                    if ("chatAsync".equals(name)) return owner.async((String) args[0]);
                    if ("chat".equals(name)) {
                        @SuppressWarnings("unchecked") Consumer<ChatResponse> consumer = (Consumer<ChatResponse>) args[1];
                        Runnable done = args.length >= 4 ? (Runnable) args[2] : () -> { };
                        @SuppressWarnings("unchecked") Consumer<Throwable> error = args.length >= 4
                                ? (Consumer<Throwable>) args[3] : failure -> { throw new IllegalStateException(failure); };
                        ChatCall external = args.length >= 5 ? (ChatCall) args[4] : null;
                        owner.stream((String) args[0], consumer, done, error, external);
                        return null;
                    }
                    if ("chatSync".equals(name) || "chatSyncWithResponse".equals(name)) {
                        try (ChatCall call = owner.admit()) {
                            Thread thread = Thread.currentThread();
                            call.onCancel(thread::interrupt);
                            return ReflectUtils.invokeProxy(client, method, args);
                        }
                    }
                    Object result = ReflectUtils.invokeProxy(client, method, args);
                    return result == client ? proxy : result;
                }).build();
    }

    private ChatCall admit() {
        if (closed.get()) throw new IllegalStateException("客户端已关闭");
        AutoCloseable permit;
        Thread worker = Thread.currentThread();
        admissions.add(worker);
        try {
            if (closed.get()) throw new java.util.concurrent.CancellationException();
            state.limit(limit.getAsInt());
            permit = state.acquire(waitMillis);
        } finally { admissions.remove(worker); }
        final ChatCall[] holder = new ChatCall[1];
        ChatCall call = new ChatCall(delegate, error -> {
            calls.remove(holder[0]);
            try { permit.close(); } catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        holder[0] = call;
        calls.add(call);
        if (closed.get()) { call.cancel(); throw new java.util.concurrent.CancellationException(); }
        return call;
    }

    private ChatCall openExternal() {
        ChatCall admission = admit();
        try {
            ChatCall nested = delegate.openCall();
            if (nested.isFinished()) {
                admission.fail(null);
                return nested;
            }
            ChatCall result = new ChatCall(nested.client(), error -> {
                try { nested.fail(error); } finally { admission.fail(error); }
            });
            admission.onCancel(result::cancel);
            result.onCancel(nested::cancel);
            return result;
        } catch (RuntimeException | Error error) { admission.fail(error); throw error; }
    }

    private CompletableFuture<ChatSyncResponse> async(String prompt) {
        CompletableFuture<ChatSyncResponse> result = new CompletableFuture<>();
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicReference<ChatCall> current = new AtomicReference<>();
        result.whenComplete((value, error) -> {
            if (result.isCancelled()) {
                Thread thread = worker.get();
                if (thread != null) thread.interrupt();
                ChatCall call = current.get();
                if (call != null) call.cancel();
            }
        });
        // Admission happens on the worker, so waiting never blocks the caller.
        CompletableFuture.runAsync(() -> {
            worker.set(Thread.currentThread());
            ChatCall call = null;
            try {
                if (result.isCancelled()) return;
                call = admit();
                current.set(call);
                if (result.isCancelled()) call.cancel();
                if (call.isFinished()) return;
                CompletableFuture<ChatSyncResponse> upstream = delegate.chatAsync(prompt);
                call.onCancel(() -> upstream.cancel(true));
                ChatCall owned = call;
                upstream.whenComplete((value, error) -> {
                    owned.fail(error);
                    if (error == null) result.complete(value); else result.completeExceptionally(error);
                });
            } catch (Throwable error) {
                if (call != null) call.fail(error);
                result.completeExceptionally(error);
            } finally {
                worker.set(null);
            }
        });
        return result;
    }

    private void stream(String prompt, Consumer<ChatResponse> consumer, Runnable done,
                        Consumer<Throwable> error, ChatCall external) {
        ChatCall call;
        Thread admitting = Thread.currentThread();
        AtomicBoolean waiting = new AtomicBoolean(true);
        if (external != null) external.onCancel(() -> { if (waiting.get()) admitting.interrupt(); });
        try {
            if (external != null && external.isFinished()) return;
            call = admit();
        } catch (RuntimeException failure) {
            error.accept(failure);
            return;
        } finally {
            waiting.set(false);
        }
        if (external != null) external.onCancel(call::cancel);
        if (call.isFinished()) return;
        AtomicBoolean terminal = new AtomicBoolean();
        Consumer<Throwable> failed = failure -> {
            if (terminal.compareAndSet(false, true) && call.finish(failure)) {
                error.accept(failure);
            }
        };
        Runnable complete = () -> {
            if (terminal.compareAndSet(false, true) && call.finish(null)) {
                done.run();
            }
        };
        try {
            delegate.chat(prompt, response -> {
                if (terminal.get() || call.isFinished() || response == null) return;
                if (response.getState() == ChatResponse.State.ERROR) {
                    failed.accept(new IllegalStateException(response.getErrorMessage()));
                } else if (response.getState() == ChatResponse.State.STOP) {
                    if (terminal.compareAndSet(false, true) && call.finish(null)) {
                        try { consumer.accept(response); } finally { done.run(); }
                    }
                } else consumer.accept(response);
            }, complete, failed, call);
        } catch (Throwable failure) { failed.accept(failure); }
    }
}
