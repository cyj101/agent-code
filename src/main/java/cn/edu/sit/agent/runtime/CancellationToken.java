package cn.edu.sit.agent.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Cancellation belongs to one run; registered callbacks are removed after use.
 */
public final class CancellationToken
{
    private final Map<Object, Runnable> callbacks = new LinkedHashMap<>();
    private volatile boolean cancelled;

    public void cancel()
    {
        ArrayList<Runnable> pending;
        synchronized (callbacks)
        {
            if (cancelled)
            {
                return;
            }
            cancelled = true;
            pending = new ArrayList<>(callbacks.values());
            callbacks.clear();
        }
        pending.forEach(CancellationToken::invoke);
    }

    public boolean isCancelled()
    {
        return cancelled || Thread.currentThread().isInterrupted();
    }

    /**
     * Explicit cancellation, independent of the calling thread's interrupt flag.
     */
    public boolean isCancellationRequested()
    {
        return cancelled;
    }

    public Registration onCancel(Runnable callback)
    {
        Objects.requireNonNull(callback);
        Object key = new Object();
        synchronized (callbacks)
        {
            if (!cancelled)
            {
                callbacks.put(key, callback);
                return () ->
                {
                    synchronized (callbacks)
                    {
                        callbacks.remove(key);
                    }
                };
            }
        }
        invoke(callback);
        return () ->
        {
        };
    }

    private static void invoke(Runnable callback)
    {
        try
        {
            callback.run();
        } catch (RuntimeException ignored)
        {
            // One failing callback must not prevent cancellation of other resources.
        }
    }

    @FunctionalInterface
    public interface Registration extends AutoCloseable
    {
        @Override
        void close();
    }
}
