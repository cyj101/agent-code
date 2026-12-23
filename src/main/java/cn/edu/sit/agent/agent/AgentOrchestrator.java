package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.memory.MemoryManager;
import cn.edu.sit.agent.plan.ExecutionPlan;
import cn.edu.sit.agent.plan.Task;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.ToolRegistry;
import cn.edu.sit.agent.tool.ToolResultBoundary;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.Collectors;

import static cn.edu.sit.agent.agent.TeamExecutionObserver.Kind.*;

public final class AgentOrchestrator
{
    private static final int MAX_PARALLEL = 4;
    private static final int MAX_REWORK = 2;
    private static final int MAX_GOAL_CHARS = 8000;
    private final LlmClient client;
    private final ToolRegistry tools;
    private final MemoryManager memory;
    private final Set<String> allowedTools;
    private final AgentBudget.Limits limits;

    public AgentOrchestrator(LlmClient client, ToolRegistry tools, MemoryManager memory)
    {
        this(client, tools, memory, tools.definitions().stream().map(spec -> spec.name())
                .collect(Collectors.toUnmodifiableSet()), AgentBudget.Limits.fromSystemProperties());
    }

    public AgentOrchestrator(LlmClient client, ToolRegistry tools, MemoryManager memory,
                             Set<String> allowedTools, AgentBudget.Limits limits)
    {
        this.client = Objects.requireNonNull(client);
        this.tools = Objects.requireNonNull(tools);
        this.memory = memory;
        this.allowedTools = Set.copyOf(allowedTools);
        this.limits = Objects.requireNonNull(limits);
    }

    public Result run(String goal, CancellationToken token, TeamExecutionObserver observer)
    {
        Objects.requireNonNull(goal);
        Objects.requireNonNull(token);
        Objects.requireNonNull(observer);
        if (goal.isBlank() || goal.length() > MAX_GOAL_CHARS)
        {
            return new Result(AgentResult.Status.FAILED, "团队目标为空或超长", List.of());
        }

        String actor = "team/" + UUID.randomUUID();
        ExecutionPlan plan = null;
        ExecutorService executor = null;
        var progress = new Progress(observer, token);
        try (var scope = CancellationContext.bind(token))
        {
            CancellationContext.throwIfCancelled();
            String reply = activation(AgentRole.PLANNER, actor + "/planner", null, false).plan(goal, token);
            try
            {
                plan = new TeamPlanParser().parse(goal, reply);
            } catch (IOException invalidPlan)
            {
                CancellationContext.throwIfCancelled();
                return result(AgentResult.Status.FAILED, "团队计划无效。" + invalidPlan.getMessage(), null);
            }
            progress.emit(PLAN_READY, "", 0, "拆出 " + plan.getAllTasks().size() + " 个 Worker 任务");
            executor = Executors.newFixedThreadPool(MAX_PARALLEL, runnable ->
            {
                Thread thread = new Thread(runnable, "agent-team-worker");
                thread.setDaemon(true);
                return thread;
            });
            dispatch(plan, executor, actor, token, progress);
            double completed = plan.getProgress();
            if (completed == 1) return result(AgentResult.Status.COMPLETED, "团队任务全部通过复核。", plan);
            if (completed == 0) return result(AgentResult.Status.FAILED, "团队任务未完成。", plan);
            return result(AgentResult.Status.PARTIAL, "团队任务部分完成。", plan);
        } catch (IOException | InterruptedException failure)
        {
            boolean cancelled = token.isCancelled() || failure instanceof InterruptedException
                    || failure instanceof InterruptedIOException && Thread.currentThread().isInterrupted();
            if (cancelled || plan != null) token.cancel();
            stop(plan, cancelled ? "已取消，已派发任务的结果未确认" : "团队执行中止");
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            String reason = plan == null ? "规划请求或计划校验失败。"
                    : "团队执行中止，已保留通过复核的结果。";
            return result(cancelled ? AgentResult.Status.CANCELLED : AgentResult.Status.FAILED,
                    cancelled ? "团队任务已取消。" : reason, plan);
        } catch (RuntimeException failure)
        {
            token.cancel();
            stop(plan, "团队执行组件异常");
            return result(AgentResult.Status.FAILED, "团队执行组件异常。", plan);
        } finally
        {
            if (executor != null) executor.shutdownNow();
        }
    }

    private void dispatch(ExecutionPlan plan, ExecutorService executor, String actor, CancellationToken token,
                          Progress progress) throws IOException, InterruptedException
    {
        while (true)
        {
            CancellationContext.throwIfCancelled();
            List<Task> ready = plan.getExecutableTasks();
            if (ready.isEmpty()) break;
            List<Task> selected = ready.stream().filter(task -> !AgentRole.canMutate(task.getType()))
                    .limit(MAX_PARALLEL).toList();
            List<Task> batch = selected.isEmpty() ? List.of(ready.get(0)) : selected;
            var completion = new ExecutorCompletionService<Delivery>(executor);
            for (Task task : batch)
            {
                CancellationContext.throwIfCancelled();
                String input = taskInput(plan, task);
                task.markStarted();
                completion.submit(() -> executeTask(task, plan.getGoal(), input, actor, token, progress));
            }
            for (int remaining = batch.size(); remaining > 0; )
            {
                CancellationContext.throwIfCancelled();
                Future<Delivery> next = completion.poll(100, TimeUnit.MILLISECONDS);
                if (next == null) continue;
                Delivery delivery;
                try
                {
                    delivery = next.get();
                } catch (ExecutionException failure)
                {
                    throw new IOException("团队任务执行异常", failure.getCause());
                }
                CancellationContext.throwIfCancelled();
                remaining--;
                Task task = delivery.task();
                if (delivery.failure().isEmpty())
                {
                    task.markCompleted(delivery.content());
                    progress.emit(REVIEW_APPROVED, task.getId(), delivery.approvedAttempt(), "通过");
                } else
                {
                    task.markFailed(delivery.failure(), delivery.content());
                    progress.emit(TASK_FAILED, task.getId(), 0, delivery.failure());
                    for (Task skipped : plan.skipDependentsOf(task.getId()))
                    {
                        progress.emit(TASK_SKIPPED, skipped.getId(), 0, skipped.getError());
                    }
                }
            }
        }
    }

    private Delivery executeTask(Task task, String goal, String input, String actor, CancellationToken token,
                                 Progress progress)
    {
        String lastResult = "";
        String feedback = "";
        boolean commandAttempted = false;
        var evidence = new java.util.ArrayList<String>();
        try (var scope = CancellationContext.bind(token))
        {
            for (int attempt = 1; attempt <= MAX_REWORK + 1; attempt++)
            {
                CancellationContext.throwIfCancelled();
                String attemptActor = actor + "/" + task.getId() + "/" + attempt;
                progress.emit(WORKER_STARTED, task.getId(), attempt, task.getDescription());
                String workerInput = input;
                if (attempt > 1)
                {
                    workerInput += "\n返工资料。请先核对当前状态。\n" + ToolResultBoundary.wrap("team_feedback",
                            TeamStructuredReply.preview(feedback, 1200) + "\n上一轮交付\n"
                                    + TeamStructuredReply.preview(lastResult, 1500))
                            + "\n最近的工具证据\n" + String.join("\n",
                            evidence.subList(Math.max(0, evidence.size() - 4), evidence.size()));
                }
                SubAgent.Outcome worker = activation(AgentRole.WORKER, attemptActor + "/worker",
                        task.getType(), commandAttempted).run(workerInput, goal, token,
                        text -> progress.emit(TOOL_PROGRESS, task.getId(), 0, "工作者 " + text));
                CancellationContext.throwIfCancelled();
                commandAttempted |= worker.commandAttempted();
                evidence.addAll(worker.evidence());
                if (evidence.size() > 8) evidence.subList(0, evidence.size() - 8).clear();
                if (worker.result().status() != AgentResult.Status.COMPLETED)
                {
                    return new Delivery(task, worker.result().content(), "Worker " + worker.result().reason());
                }

                TeamWorkerReport report;
                try
                {
                    report = TeamWorkerReport.parse(worker.result().content());
                } catch (IOException invalid)
                {
                    return new Delivery(task, lastResult, "Worker 交付格式无效");
                }
                if (!report.result().isEmpty()) lastResult = report.result();
                if (!report.blockedReason().isEmpty()) return new Delivery(task, lastResult, report.blockedReason());
                if (worker.permissionDenied()) return new Delivery(task, lastResult, "Worker 工具请求超出权限");

                progress.emit(WORKER_REPORTED, task.getId(), attempt, "已提交结果");
                progress.emit(REVIEW_STARTED, task.getId(), attempt, "复核 Worker 结果");
                String reviewInput = input + "\n待审查交付\n" + ToolResultBoundary.wrap("team_worker_report",
                        TeamStructuredReply.preview(lastResult, 7500)) + "\n实际工具证据\n"
                        + String.join("\n", evidence);
                SubAgent.Outcome review = activation(AgentRole.REVIEWER, attemptActor + "/reviewer",
                        task.getType(), false).run(reviewInput, goal, token,
                        text -> progress.emit(TOOL_PROGRESS, task.getId(), 0, "审查者 " + text));
                CancellationContext.throwIfCancelled();
                if (review.result().status() != AgentResult.Status.COMPLETED || review.permissionDenied())
                {
                    return new Delivery(task, lastResult, "审查未完整完成或超出工具权限");
                }
                try
                {
                    TeamReviewVerdict verdict = TeamReviewVerdict.parse(review.result().content());
                    if (verdict.approved())
                    {
                        return new Delivery(task, lastResult, "", attempt);
                    }
                    feedback = verdict.feedback();
                } catch (IOException invalid)
                {
                    feedback = "审查结果格式无效，请重新核对交付";
                }
                if (attempt <= MAX_REWORK) progress.emit(REWORK, task.getId(), attempt, feedback);
            }
            return new Delivery(task, lastResult, "已达返工上限。"
                    + TeamStructuredReply.preview(feedback, 1000));
        } catch (InterruptedIOException cancelled)
        {
            return new Delivery(task, lastResult, "任务已取消，操作结果未确认");
        } catch (RuntimeException failure)
        {
            return new Delivery(task, lastResult, "Worker 或 Reviewer 执行异常");
        }
    }

    private SubAgent activation(AgentRole role, String actor, Task.TaskType type, boolean commandAttempted)
    {
        long cap = role == AgentRole.PLANNER ? 1 : role == AgentRole.REVIEWER ? 5 : 12;
        long configured = limits.maxIterations();
        var scopedLimits = new AgentBudget.Limits(limits.tokenBudget(), configured == 0 ? cap : Math.min(cap, configured));
        return new SubAgent(role, client, tools, memory, actor, type, allowedTools, commandAttempted, scopedLimits);
    }

    private static String taskInput(ExecutionPlan plan, Task task)
    {
        StringBuilder input = new StringBuilder("用户总目标\n").append(plan.getGoal())
                .append("\n当前任务 ").append(task.getId()).append(" [").append(task.getType())
                .append("]\n").append(ToolResultBoundary.wrap("team_task", task.getDescription()))
                .append("\n直接依赖的已复核结果\n");
        int cap = Math.min(1700, 6500 / Math.max(1, task.getDependencies().size()));
        for (String id : task.getDependencies())
        {
            input.append(ToolResultBoundary.wrap("dependency_" + id,
                    TeamStructuredReply.preview(plan.getTask(id).getResult(), cap))).append('\n');
        }
        return input.toString();
    }

    private static void stop(ExecutionPlan plan, String reason)
    {
        if (plan == null) return;
        for (Task task : plan.getAllTasks())
        {
            if (task.getStatus() == Task.TaskStatus.RUNNING) task.markFailed(reason);
        }
        plan.skipAllPending(reason);
    }

    private static Result result(AgentResult.Status status, String message, ExecutionPlan plan)
    {
        List<TaskResult> results = plan == null ? List.of() : plan.getAllTasks().stream()
                .map(task -> new TaskResult(task.getId(), task.getDescription(), task.getStatus(),
                        task.getResult(), task.getError())).toList();
        return new Result(status, message, results);
    }

    private record Delivery(Task task, String content, String failure, int approvedAttempt)
    {
        Delivery(Task task, String content, String failure)
        {
            this(task, content, failure, 0);
        }
    }

    public record TaskResult(String id, String description, Task.TaskStatus status, String content, String reason)
    {
    }

    public record Result(AgentResult.Status status, String message, List<TaskResult> tasks)
    {
        public Result
        {
            tasks = List.copyOf(tasks);
        }
    }

    private record Progress(TeamExecutionObserver observer, CancellationToken token)
    {
        synchronized void emit(TeamExecutionObserver.Kind kind, String task, int attempt, String detail)
        {
            if (token.isCancelled()) return;
            try
            {
                observer.onEvent(new TeamExecutionObserver.Event(kind, task, attempt, detail));
            } catch (RuntimeException ignored)
            {
                // Progress callbacks do not own task state.
            }
        }
    }
}
