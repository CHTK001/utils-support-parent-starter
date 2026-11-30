package com.chua.common.support.ai.chat;

/** Local admission failure; it says nothing about upstream health. */
public final class LocalCapacityException extends IllegalStateException {
    public LocalCapacityException() {
        super("供应商并发已满，请稍后重试");
    }

    /** @param error wrapped failure @return whether admission or cancellation caused it */
    public static boolean isLocal(Throwable error) {
        for (int depth = 0; error != null && depth < 32; depth++, error = error.getCause()) {
            if (error instanceof LocalCapacityException || error instanceof java.util.concurrent.CancellationException
                    || error instanceof InterruptedException) return true;
        }
        return false;
    }

    /** @param error wrapped failure @return whether the caller cancelled or was interrupted */
    public static boolean isCancellation(Throwable error) {
        for (int depth = 0; error != null && depth < 32; depth++, error = error.getCause()) {
            if (error instanceof java.util.concurrent.CancellationException || error instanceof InterruptedException) return true;
        }
        return false;
    }
}
