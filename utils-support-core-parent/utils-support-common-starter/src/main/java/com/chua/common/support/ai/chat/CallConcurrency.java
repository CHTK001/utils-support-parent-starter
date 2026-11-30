package com.chua.common.support.ai.chat;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Stable admission state. Changing the limit never replaces the in-flight counter. */
public final class CallConcurrency {
    private int limit;
    private int active;
    private int waiting;

    /** @param value effective limit; zero means unlimited */
    public synchronized void limit(int value) {
        limit = Math.max(0, value);
        notifyAll();
    }

    /** @param waitMillis maximum queue time @return idempotent permit */
    public synchronized AutoCloseable acquire(long waitMillis) {
        long remaining = TimeUnit.MILLISECONDS.toNanos(Math.max(0, waitMillis));
        long end = System.nanoTime() + remaining;
        boolean queued = false;
        try {
            while (limit > 0 && active >= limit) {
                if (remaining <= 0) throw new LocalCapacityException();
                if (!queued) { waiting++; queued = true; }
                try {
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.util.concurrent.CancellationException("等待供应商名额时已取消");
                }
                remaining = end - System.nanoTime();
            }
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            active++;
        } finally {
            if (queued) waiting--;
        }
        AtomicBoolean released = new AtomicBoolean();
        return () -> {
            if (released.compareAndSet(false, true)) {
                synchronized (CallConcurrency.this) { active--; CallConcurrency.this.notifyAll(); }
            }
        };
    }

    /** @return coherent local runtime snapshot */
    public synchronized Snapshot snapshot() { return new Snapshot(active, limit, waiting); }

    /** @param active calls holding permits @param limit effective maximum @param waiting queued calls */
    public record Snapshot(int active, int limit, int waiting) { }
}
