package cn.edu.sit.agent.runtime;

import java.io.InterruptedIOException;
import java.util.Objects;

/** Thread-scoped binding only: no process-wide token shared by unrelated runs. */
public final class CancellationContext {
    private static final ThreadLocal<CancellationToken> CURRENT = new ThreadLocal<>();

    private CancellationContext() {
    }

    public static Scope bind(CancellationToken token) {
        Objects.requireNonNull(token);
        CancellationToken previous = CURRENT.get();
        CURRENT.set(token);
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }

    public static CancellationToken current() {
        return CURRENT.get();
    }

    public static boolean isCancelled() {
        CancellationToken token = CURRENT.get();
        return Thread.currentThread().isInterrupted() || token != null && token.isCancelled();
    }

    public static void throwIfCancelled() throws InterruptedIOException {
        if (isCancelled()) {
            throw new InterruptedIOException("当前任务已取消");
        }
    }

    public static CancellationToken.Registration onCancel(Runnable callback) {
        CancellationToken token = CURRENT.get();
        return token == null ? () -> { } : token.onCancel(callback);
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
