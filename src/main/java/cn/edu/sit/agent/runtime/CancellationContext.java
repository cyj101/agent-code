package cn.edu.sit.agent.runtime;

import java.io.InterruptedIOException;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Thread-scoped binding only: no process-wide token shared by unrelated runs.
 */
public final class CancellationContext
{
    private static final Scope NO_OP = () ->
    {
    };
    private static final ThreadLocal<Binding> CURRENT = new ThreadLocal<>();

    private CancellationContext()
    {
    }

    public static Scope bind(CancellationToken token)
    {
        return bindBatch(token, token, () -> NO_OP);
    }

    /**
     * Preserve the HITL task identity while bounding the lifetime of a batch.
     */
    public static Scope bindBatch(CancellationToken taskToken, CancellationToken batchToken, Supplier<Scope> pause)
    {
        Binding previous = CURRENT.get();
        CURRENT.set(new Binding(taskToken, Objects.requireNonNull(batchToken), Objects.requireNonNull(pause)));
        return () ->
        {
            if (previous == null)
            {
                CURRENT.remove();
            } else
            {
                CURRENT.set(previous);
            }
        };
    }

    public static CancellationToken current()
    {
        Binding binding = CURRENT.get();
        return binding == null ? null : binding.effective();
    }

    public static CancellationToken taskToken()
    {
        Binding binding = CURRENT.get();
        return binding == null ? null : binding.task();
    }

    public static Scope pauseExecutionBudget()
    {
        Binding binding = CURRENT.get();
        return binding == null ? NO_OP : binding.pause().get();
    }

    public static boolean isCancelled()
    {
        CancellationToken token = current();
        CancellationToken task = taskToken();
        return Thread.currentThread().isInterrupted() || token != null && token.isCancellationRequested()
                || task != null && task.isCancellationRequested();
    }

    public static void throwIfCancelled() throws InterruptedIOException
    {
        if (isCancelled())
        {
            throw new InterruptedIOException("当前任务已取消");
        }
    }

    public static CancellationToken.Registration onCancel(Runnable callback)
    {
        CancellationToken token = current();
        return token == null ? () ->
        {
        } : token.onCancel(callback);
    }

    private record Binding(CancellationToken task, CancellationToken effective, Supplier<Scope> pause)
    {
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable
    {
        @Override
        void close();
    }
}
