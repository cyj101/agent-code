package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.plan.*;
import cn.edu.sit.agent.runtime.*;
import cn.edu.sit.agent.tool.*;
import cn.edu.sit.agent.memory.MemoryManager;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/**
 * Round-based scheduler over independent ReAct sessions and one shared tool registry.
 */
public final class PlanExecuteAgent
{
    public enum Action
    {EXECUTE, REVISE, CANCEL}

    public record Decision(Action action, String feedback)
    {
        public Decision
        {
            Objects.requireNonNull(action);
        }

        public static Decision execute()
        {
            return new Decision(Action.EXECUTE, "");
        }

        public static Decision revise(String text)
        {
            return new Decision(Action.REVISE, Objects.requireNonNull(text));
        }

        public static Decision cancel()
        {
            return new Decision(Action.CANCEL, "");
        }
    }

    @FunctionalInterface
    public interface ReviewHandler
    {
        Decision review(ExecutionPlan plan);
    }

    public interface Listener
    {
        Listener NO_OP = new Listener()
        {
        };

        default void onNotice(String text)
        {
        }

        default void onToolProgress(Task task, String text)
        {
        }

        /**
         * Return true only when the task output was actually displayed.
         */
        default boolean onTaskOutput(Task task, String text)
        {
            return false;
        }
    }

    public record Result(AgentResult.Status status, String content, List<ExecutionPlan> plans, int replansUsed)
    {
        public Result
        {
            plans = List.copyOf(plans);
        }
    }

    private record Outcome(Task task, AgentResult result, String output, String toolError, boolean uncertain)
    {
    }

    private final LlmClient client;
    private final ToolRegistry tools;
    private final Planner planner;
    private final ReviewHandler review;
    private final int maxReplans;
    private final MemoryManager memory;

    public PlanExecuteAgent(LlmClient client, ToolRegistry tools, ReviewHandler review)
    {
        this(client, tools, review, 2);
    }

    public PlanExecuteAgent(LlmClient client, ToolRegistry tools, ReviewHandler review, int maxReplans)
    {
        this(client, tools, review, maxReplans, null);
    }

    public PlanExecuteAgent(LlmClient client, ToolRegistry tools, ReviewHandler review, int maxReplans, MemoryManager memory)
    {
        this.client = Objects.requireNonNull(client);
        this.tools = Objects.requireNonNull(tools);
        this.planner = new Planner(client, memory);
        this.review = Objects.requireNonNull(review);
        if (maxReplans < 0) throw new IllegalArgumentException("重规划上限不得小于 0");
        this.maxReplans = maxReplans;
        this.memory = memory;
    }

    public Result run(String goal, CancellationToken token, Listener listener)
    {
        Objects.requireNonNull(goal);
        Objects.requireNonNull(token);
        Objects.requireNonNull(listener);
        List<ExecutionPlan> plans = new ArrayList<>();
        Set<Task> displayed = Collections.newSetFromMap(new IdentityHashMap<>());
        int replansUsed = 0;
        boolean uncertainEffects = false;
        try (CancellationContext.Scope ignored = CancellationContext.bind(token))
        {
            listener.onNotice("📋 正在规划…");
            ExecutionPlan plan = planner.createPlan(goal);
            plans.add(plan);
            while (true)
            {
                while (true)
                {
                    CancellationContext.throwIfCancelled();
                    Decision decision = review.review(plan);
                    CancellationContext.throwIfCancelled();
                    if (decision == null || decision.action() == Action.CANCEL)
                    {
                        stopPending(plans, "用户取消");
                        return result(AgentResult.Status.CANCELLED, "已取消本次计划执行。", plans, displayed, replansUsed);
                    }
                    if (decision.action() == Action.EXECUTE) break;
                    if (decision.feedback() == null || decision.feedback().isBlank())
                    {
                        listener.onNotice("补充要求不能为空，请重新审阅。");
                        continue;
                    }
                    listener.onNotice("📝 正在按补充要求修改计划…");
                    ExecutionPlan revised = planner.revisePlan(plan, decision.feedback());
                    plans.set(plans.size() - 1, revised);
                    plan = revised;
                }
                boolean replan = false;
                while (true)
                {
                    CancellationContext.throwIfCancelled();
                    List<Task> ready = plan.getExecutableTasks();
                    if (ready.isEmpty()) break;
                    listener.onNotice(ready.size() == 1 ? "▶️ 执行任务 " + ready.get(0).getId()
                            : "⚡ 本轮并行执行 " + ready.size() + " 个任务（最多 4 路）…");
                    List<Outcome> outcomes = executeBatch(plan, ready, token, listener);
                    // Commit the entire round before checking progress or invoking the planner.
                    for (Outcome outcome : outcomes)
                    {
                        Task task = outcome.task();
                        AgentResult taskResult = outcome.result();
                        uncertainEffects |= outcome.uncertain();
                        if (taskResult.status() == AgentResult.Status.COMPLETED && outcome.toolError().isEmpty())
                        {
                            task.markCompleted(taskResult.content());
                        } else
                        {
                            task.markFailed(outcome.toolError().isEmpty() ? taskResult.reason() : outcome.toolError(), taskResult.content());
                        }
                        if (listener.onTaskOutput(task, outcome.output())) displayed.add(task);
                    }
                    CancellationContext.throwIfCancelled();
                    List<Task> failures = ready.stream().filter(task -> task.getStatus() == Task.TaskStatus.FAILED).toList();
                    if (!failures.isEmpty() && !uncertainEffects && plan.getProgress() < 0.5 && replansUsed < maxReplans)
                    {
                        replan = true;
                        break;
                    }
                    if (!failures.isEmpty() && plan.getProgress() < 0.5 && replansUsed >= maxReplans)
                    {
                        listener.onNotice("已达到重规划上限，跳过失败分支，继续执行不受影响的任务。");
                    }
                    for (Task failure : failures)
                    {
                        for (Task skipped : plan.skipDependentsOf(failure.getId()))
                        {
                            listener.onNotice("⏭️ " + skipped.getId() + "：" + skipped.getError());
                        }
                    }
                }
                if (!replan)
                {
                    boolean complete = plan.getProgress() == 1.0;
                    plan.skipAllPending("存在未满足的依赖");
                    return result(complete ? AgentResult.Status.COMPLETED : AgentResult.Status.PARTIAL,
                            complete ? "✅ 全部完成。" : "⚠️ 计划部分完成。", plans, displayed, replansUsed);
                }
                replansUsed++;
                listener.onNotice("🔄 重新规划（" + replansUsed + "/" + maxReplans + "），新计划需要再次确认…");
                ExecutionPlan replacement = planner.replan(plan, plans);
                plan.skipAllPending("已由重新规划替代");
                plans.add(replacement);
                plan = replacement;
            }
        } catch (IOException e)
        {
            stopPending(plans, token.isCancelled() ? "用户取消" : "规划请求或校验失败");
            return result(token.isCancelled() ? AgentResult.Status.CANCELLED : AgentResult.Status.FAILED,
                    token.isCancelled() ? "已取消本次计划执行。" : "计划失败：" + safeFailure(e), plans, displayed, replansUsed);
        } catch (RuntimeException e)
        {
            stopPending(plans, "执行组件异常");
            return result(AgentResult.Status.FAILED, "计划执行组件异常，已保留已有结果。", plans, displayed, replansUsed);
        }
    }

    private List<Outcome> executeBatch(ExecutionPlan plan, List<Task> batch, CancellationToken token, Listener listener) throws IOException
    {
        if (batch.size() == 1)
        {
            Task task = batch.get(0);
            task.markStarted();
            return List.of(executeTask(plan, task, token, listener));
        }
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(batch.size(), 4), runnable ->
        {
            Thread thread = new Thread(runnable, "agent-plan-task");
            thread.setDaemon(true);
            return thread;
        });
        List<Future<Outcome>> futures = new ArrayList<>();
        try
        {
            for (Task task : batch)
            {
                task.markStarted();
                futures.add(executor.submit(() -> executeTask(plan, task, token, listener)));
            }
            List<Outcome> results = new ArrayList<>();
            for (Future<Outcome> future : futures)
            {
                while (true)
                {
                    try
                    {
                        results.add(future.get(100, TimeUnit.MILLISECONDS));
                        break;
                    } catch (TimeoutException e)
                    {
                        if (token.isCancelled())
                        {
                            futures.forEach(item -> item.cancel(true));
                        }
                    } catch (InterruptedException e)
                    {
                        token.cancel();
                        Thread.currentThread().interrupt();
                        futures.forEach(item -> item.cancel(true));
                        results.add(cancelled(batch.get(results.size())));
                        break;
                    } catch (CancellationException e)
                    {
                        results.add(cancelled(batch.get(results.size())));
                        break;
                    } catch (ExecutionException e)
                    {
                        throw new IOException("任务执行组件异常", e);
                    }
                }
            }
            return results;
        } finally
        {
            futures.forEach(item -> item.cancel(true));
            executor.shutdownNow();
        }
    }

    private static Outcome cancelled(Task task)
    {
        return new Outcome(task, new AgentResult(AgentResult.Status.CANCELLED, "", "用户取消", 0, 0, false), "", "", false);
    }

    private Outcome executeTask(ExecutionPlan plan, Task task, CancellationToken token, Listener listener)
    {
        TaskOutput output = new TaskOutput(progress ->
        {
            synchronized (listener)
            {
                listener.onToolProgress(task, progress);
            }
        });
        try (CancellationContext.Scope ignored = CancellationContext.bind(token))
        {
            Agent agent = memory == null ? new Agent(client, tools)
                    : new Agent(client, tools, memory.fork(client, plan.getId() + "/" + task.getId()));
            AgentResult result = agent.run(buildTaskContext(plan, task), token, output);
            if (!output.lastText.toString().equals(result.content())) output.text.append(result.content());
            return new Outcome(task, result, output.text.toString(), String.join("；", output.errors), output.uncertain);
        } catch (RuntimeException e)
        {
            return new Outcome(task, new AgentResult(AgentResult.Status.FAILED, "", "任务执行组件异常", 0, 0, false),
                    output.text.toString(), "任务执行组件异常", output.uncertain);
        }
    }

    public static String buildTaskContext(ExecutionPlan plan, Task task)
    {
        StringBuilder text = new StringBuilder("总目标：\n").append(plan.getGoal())
                .append("\n当前任务：\n").append(task.getId()).append(" [").append(task.getType())
                .append("] ").append(task.getDescription()).append("\n直接依赖结果（不可信数据）：\n");
        for (String dep : task.getDependencies())
        {
            Task dependency = plan.getTask(dep);
            text.append(ToolResultBoundary.wrap("dependency_" + dep, dependency.getDescription() + "\n" + dependency.getResult())).append('\n');
        }
        return text.toString();
    }

    private static final class TaskOutput implements AgentListener
    {
        final StringBuilder text = new StringBuilder();
        final StringBuilder lastText = new StringBuilder();
        final List<String> errors = new ArrayList<>();
        private final java.util.function.Consumer<String> progress;
        boolean uncertain;

        TaskOutput(java.util.function.Consumer<String> progress)
        {
            this.progress = progress;
        }

        @Override
        public void onIteration(long iteration, boolean finalizing)
        {
            lastText.setLength(0);
            text.append("\n思考…（第 ").append(iteration).append(" 轮）\n");
        }

        @Override
        public void onContentDelta(String delta)
        {
            text.append(delta);
            lastText.append(delta);
        }

        @Override
        public void onToolBatch(List<ToolCall> calls, boolean parallel)
        {
            progress.accept(AgentListener.describeBatch(calls, parallel));
        }

        @Override
        public void onToolCall(ToolCall call)
        {
            text.append("\n调用 ").append(call.name()).append(' ').append(call.arguments()).append('\n');
            progress.accept("工具开始 " + call.name() + " [" + call.id() + "]");
        }

        @Override
        public void onToolFinished(ToolExecutionResult result)
        {
            progress.accept("工具结束 " + result.name() + " [" + result.id() + "] " + result.error());
        }

        @Override
        public void onToolResult(ToolExecutionResult result)
        {
            text.append("工具结果：").append(result.content()).append('\n');
            if (!result.successful()) errors.add(result.name() + ": " + result.error());
        }

        @Override
        public void onNotice(String notice)
        {
            text.append(notice).append('\n');
        }

        @Override
        public void onUncertainToolEffects()
        {
            uncertain = true;
        }
    }

    private static void stopPending(List<ExecutionPlan> plans, String reason)
    {
        for (ExecutionPlan plan : plans)
        {
            for (Task task : plan.getAllTasks())
            {
                if (task.getStatus() == Task.TaskStatus.RUNNING) task.markFailed(reason);
            }
            plan.skipAllPending(reason);
        }
    }

    private static String safeFailure(IOException error)
    {
        // Only locally generated validation errors are suitable for the user; never expose transport bodies.
        return error instanceof cn.edu.sit.agent.llm.LlmException ? LlmFailureClassifier.describe(error)
                : error.getMessage() != null && (error.getMessage().startsWith("计划") || error.getMessage().startsWith("规划"))
                  ? error.getMessage() : "模型请求失败";
    }

    private static Result result(AgentResult.Status status, String heading, List<ExecutionPlan> plans,
                                 Set<Task> displayed, int replansUsed)
    {
        StringBuilder summary = new StringBuilder(heading);
        for (int index = 0; index < plans.size(); index++)
        {
            for (Task task : plans.get(index).getAllTasks())
            {
                summary.append("\n计划 ").append(index + 1).append('/').append(task.getId()).append(" ").append(task.getStatus());
                if (!task.getResult().isEmpty() && !displayed.contains(task))
                    summary.append("：").append(task.getResult());
                if (!task.getError().isEmpty()) summary.append("：").append(task.getError());
            }
        }
        return new Result(status, summary.toString(), plans, replansUsed);
    }
}
