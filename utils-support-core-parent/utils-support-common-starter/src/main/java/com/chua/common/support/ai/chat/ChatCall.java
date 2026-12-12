package com.chua.common.support.ai.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Owns one externally executed model call, including native SDK streams. */
public final class ChatCall implements AutoCloseable {
    private final ChatClient client;
    private final Consumer<Throwable> completion;
    private final AtomicBoolean finished = new AtomicBoolean();
    private final List<Runnable> cancellation = new ArrayList<>();
    private boolean cancelled;

    /** @param client selected concrete client @param completion releases resources and records outcome */
    public ChatCall(ChatClient client, Consumer<Throwable> completion) {
        this.client = client;
        this.completion = completion;
    }
    /** @return selected client, whose credentials and model belong to this call */
    public ChatClient client() { return client; }
    /** @return whether the call has terminated */
    public boolean isFinished() { return finished.get(); }
    /** @param action closes the actual transport when cancelled, including late registration */
    public void onCancel(Runnable action) {
        boolean run;
        synchronized (cancellation) {
            run = cancelled;
            if (!run && !finished.get()) {
                cancellation.add(action);
            }
        }
        if (run) {
            action.run();
        }
    }
    /** Cancel once; transport shutdown precedes release. */
    public void cancel() {
        List<Runnable> actions;
        synchronized (cancellation) {
            if (!finished.compareAndSet(false, true)) {
                return;
            }
            cancelled = true;
            actions = List.copyOf(cancellation);
            cancellation.clear();
        }
        try {
            for (Runnable action : actions) {
                try { action.run(); } catch (RuntimeException ignored) { /* Continue closing other resources. */ }
            }
        } finally { completion.accept(new CancellationException("模型调用已取消")); }
    }
    /** @param error terminal failure; null denotes success */
    public void fail(Throwable error) {
        finish(error);
    }
    /** @param error terminal failure, or null @return true only for the winning terminal signal */
    public boolean finish(Throwable error) {
        if (finished.compareAndSet(false, true)) {
            synchronized (cancellation) { cancellation.clear(); }
            completion.accept(error);
            return true;
        }
        return false;
    }
    @Override
    public void close() { fail(null); }
}
