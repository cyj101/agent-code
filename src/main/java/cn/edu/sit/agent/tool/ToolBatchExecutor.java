package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;

final class ToolBatchExecutor
{
    static final int MAX_READS = 4;
    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(25);

    private final ThreadPoolExecutor reads = pool(MAX_READS, "agent-tool-read");

    static Duration configuredTimeout()
    {
        long seconds;
        try
        {
            seconds = Long.parseLong(System.getProperty("agent.tool.batch.timeout.seconds", "90"));
            long nanos = Duration.ofSeconds(seconds).toNanos();
            if (nanos <= 0) throw new NumberFormatException();
        } catch (NumberFormatException | ArithmeticException invalid)
        {
            throw new IllegalArgumentException("agent.tool.batch.timeout.seconds 必须是可表示的正整数秒");
        }
        return Duration.ofSeconds(seconds);
    }

    ToolRegistry.BatchResult execute(ToolRegistry registry, List<ToolCall> calls, Duration timeout,
                                     ToolBatchObserver observer)
    {
        long budget = Objects.requireNonNull(timeout).toNanos();
        if (budget <= 0) throw new IllegalArgumentException("工具批次超时必须大于零");
        List<ToolCall> input = List.copyOf(calls);
        if (input.isEmpty()) return new ToolRegistry.BatchResult(List.of(), false, false);
        return new Run(registry, input, budget, Objects.requireNonNull(observer)).execute();
    }

    private static ThreadPoolExecutor pool(int workers, String name)
    {
        var executor = new ThreadPoolExecutor(workers, workers, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), task ->
        {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private static boolean readOnly(ToolCall call)
    {
        return ToolRegistry.PARALLEL_SAFE_TOOLS.contains(call.name());
    }

    private enum Stop
    {TIMEOUT, CANCELLED}

    private static final class Job
    {
        private final ToolCall call;
        private final CountDownLatch startAcknowledged = new CountDownLatch(1);
        private volatile boolean invoked;
        private volatile ToolExecutionResult result;
        private boolean startReported;
        private boolean reported;
        private boolean finishReported;
        private FutureTask<Void> future;
        private ThreadPoolExecutor pool;

        Job(ToolCall call)
        {
            this.call = call;
        }
    }

    /**
     * An event with a null result asks the caller to acknowledge the start.
     */
    private record Event(Job job, ToolExecutionResult result)
    {
    }

    private final class Run
    {
        private final ToolRegistry registry;
        private final List<ToolCall> calls;
        private final List<Job> jobs;
        private final ToolBatchObserver observer;
        private final CancellationToken root = CancellationContext.taskToken();
        private final CancellationToken parent = CancellationContext.current();
        private final CancellationToken batch = new CancellationToken();
        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private final Deadline deadline;
        private final ThreadPoolExecutor serial = pool(1, "agent-tool-serial");
        private volatile Stop stopped;

        Run(ToolRegistry registry, List<ToolCall> calls, long budget, ToolBatchObserver observer)
        {
            this.registry = registry;
            this.calls = calls;
            this.jobs = calls.stream().map(Job::new).toList();
            this.deadline = new Deadline(budget);
            this.observer = observer;
        }

        ToolRegistry.BatchResult execute()
        {
            boolean settled = false;
            try (var link = parent == null ? (CancellationToken.Registration) () ->
            {
            }
                    : parent.onCancel(batch::cancel))
            {
                for (int start = 0; start < jobs.size() && stopReason() == null; )
                {
                    int end = start + 1;
                    boolean read = readOnly(calls.get(start));
                    if (read)
                    {
                        while (end < calls.size() && readOnly(calls.get(end))) end++;
                    }
                    executeGroup(start, end, read ? reads : serial);
                    start = end;
                }
                ToolRegistry.BatchResult result = settle();
                settled = true;
                return result;
            } finally
            {
                if (!settled) cancelWorkers();
                serial.shutdownNow();
            }
        }

        private void executeGroup(int from, int to, ThreadPoolExecutor pool)
        {
            List<ToolCall> group = calls.subList(from, to);
            emit(() -> observer.onGroup(group, group.size() > 1));
            for (int i = from; i < to && stopReason() == null; i++)
            {
                Job job = jobs.get(i);
                job.pool = pool;
                job.future = new FutureTask<>(() ->
                {
                    executeJob(job);
                    return null;
                });
                pool.execute(job.future);
            }
            int pending = group.size();
            while (pending > 0 && stopReason() == null)
            {
                Event event;
                try
                {
                    event = events.poll(Math.min(POLL_NANOS, deadline.remaining()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException interrupted)
                {
                    Thread.currentThread().interrupt();
                    stopReason();
                    break;
                }
                if (event == null) continue;
                if (event.result() == null)
                {
                    if (stopReason() == null)
                    {
                        event.job().startReported = true;
                        emit(() -> observer.onStart(event.job().call));
                        event.job().startAcknowledged.countDown();
                    }
                } else
                {
                    pending--;
                    reportFinish(event.job(), event.result());
                }
            }
            if (pending == 0)
            {
                for (int i = from; i < to; i++) reportResult(jobs.get(i), jobs.get(i).result);
            }
        }

        private void executeJob(Job job)
        {
            try (var binding = CancellationContext.bindBatch(root, batch, deadline::pause))
            {
                if (batch.isCancelled() || deadline.remaining() == 0) return;
                events.add(new Event(job, null));
                job.startAcknowledged.await();
                complete(job, registry.execute(job.call, () -> enter(job)));
            } catch (InterruptedIOException interrupted)
            {
                if (!batch.isCancellationRequested() && stopped == null)
                {
                    complete(job, ToolExecutionResult.of(job.call,
                            job.invoked ? "工具执行被中断，结果未确认。" : "工具执行被中断，未执行。",
                            ToolExecutionResult.Error.CANCELLED));
                }
            } catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | AssertionError failure)
            {
                complete(job, ToolExecutionResult.of(job.call, "工具执行失败。", ToolExecutionResult.Error.EXECUTION_ERROR));
            }
        }

        private synchronized void enter(Job job) throws InterruptedIOException
        {
            if (stopped != null || deadline.remaining() == 0) throw new InterruptedIOException("批次已停止");
            CancellationContext.throwIfCancelled();
            job.invoked = true;
        }

        private synchronized void complete(Job job, ToolExecutionResult result)
        {
            if (stopped == null && deadline.remaining() != 0)
            {
                job.result = result;
                events.add(new Event(job, result));
            }
        }

        private synchronized Stop stopReason()
        {
            if (stopped != null) return stopped;
            if (Thread.currentThread().isInterrupted() || batch.isCancellationRequested()
                    || parent != null && parent.isCancellationRequested()
                    || root != null && root.isCancellationRequested())
            {
                stopped = Stop.CANCELLED;
            } else if (deadline.remaining() == 0)
            {
                stopped = Stop.TIMEOUT;
            }
            return stopped;
        }

        private ToolRegistry.BatchResult settle()
        {
            // An exhausted budget after the last result does not retroactively time out completed calls.
            if (stopped != null) cancelWorkers();
            var results = new ArrayList<ToolExecutionResult>(jobs.size());
            boolean uncertain = false;
            for (Job job : jobs)
            {
                ToolExecutionResult result = job.result;
                if (result == null)
                {
                    if (stopped == Stop.TIMEOUT)
                    {
                        result = ToolExecutionResult.of(job.call, job.invoked ? "已超时取消，结果未确认。" : "已超时取消，未执行。",
                                ToolExecutionResult.Error.TIMEOUT);
                        if (job.startReported) reportFinish(job, result);
                        reportResult(job, result);
                    } else
                    {
                        result = ToolExecutionResult.of(job.call, job.invoked ? "工具执行已取消，结果未确认。" : "任务已取消，该工具未执行。",
                                job.invoked ? ToolExecutionResult.Error.CANCELLED : ToolExecutionResult.Error.NOT_EXECUTED);
                        if (job.startReported) reportFinish(job, result);
                    }
                } else
                {
                    reportFinish(job, result);
                    reportResult(job, result);
                }
                if (job.invoked && registry.mayChangeState(job.call.name())
                        && (result.error() == ToolExecutionResult.Error.TIMEOUT || result.error() == ToolExecutionResult.Error.CANCELLED
                        || result.error() == ToolExecutionResult.Error.UNCONFIRMED))
                {
                    uncertain = true;
                }
                results.add(result);
            }
            return new ToolRegistry.BatchResult(results, stopped == Stop.CANCELLED, uncertain);
        }

        private void reportFinish(Job job, ToolExecutionResult result)
        {
            if (job.finishReported) return;
            job.finishReported = true;
            emit(() -> observer.onFinish(result));
        }

        private void reportResult(Job job, ToolExecutionResult result)
        {
            if (job.reported) return;
            job.reported = true;
            emit(() -> observer.onResult(result));
        }

        private void cancelWorkers()
        {
            if (stopped == Stop.CANCELLED && root != null) root.cancel();
            batch.cancel();
            for (Job job : jobs)
            {
                if (job.future == null) continue;
                job.future.cancel(true);
                job.pool.remove(job.future);
            }
        }
    }

    private static void emit(Runnable callback)
    {
        try
        {
            callback.run();
        } catch (RuntimeException ignored)
        {
            // Progress should not affect tools or the final ordered results.
        }
    }

    private static final class Deadline
    {
        private long budget;
        private long runningSince = System.nanoTime();
        private boolean paused;

        Deadline(long budget)
        {
            this.budget = budget;
        }

        synchronized long remaining()
        {
            return paused ? budget : Math.max(0, budget - (System.nanoTime() - runningSince));
        }

        synchronized CancellationContext.Scope pause()
        {
            budget = remaining();
            paused = true;
            return this::resume;
        }

        private synchronized void resume()
        {
            runningSince = System.nanoTime();
            paused = false;
        }
    }
}
