package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.llm.Message;
import cn.edu.sit.agent.llm.StreamSink;
import cn.edu.sit.agent.memory.ConversationHistory;
import cn.edu.sit.agent.memory.MemoryManager;
import cn.edu.sit.agent.plan.Task;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.ToolExecutionResult;
import cn.edu.sit.agent.tool.ToolRegistry;
import cn.edu.sit.agent.tool.ToolResultBoundary;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * One isolated role activation. Only the project tool execution boundary is shared.
 */
final class SubAgent
{
    private final AgentRole role;
    private final LlmClient client;
    private final ToolRegistry tools;
    private final MemoryManager memory;
    private final AgentBudget.Limits limits;

    SubAgent(AgentRole role, LlmClient client, ToolRegistry parentTools, MemoryManager parentMemory,
             String actor, Task.TaskType type, Set<String> allowed, boolean commandAlreadyAttempted,
             AgentBudget.Limits limits)
    {
        this.role = role;
        this.client = client;
        this.limits = limits;
        this.memory = parentMemory == null ? new MemoryManager(client) : parentMemory.fork(client, actor);
        var capabilities = allowed.stream().filter(tool -> role.allows(tool, type, commandAlreadyAttempted))
                .collect(Collectors.toUnmodifiableSet());
        tools = parentTools.restrictedTo(capabilities);
    }

    String plan(String goal, CancellationToken token) throws IOException
    {
        if (role != AgentRole.PLANNER) throw new IllegalStateException("此角色不能编制团队计划");
        var budget = new AgentBudget(limits);
        try (var scope = CancellationContext.bind(token))
        {
            CancellationContext.throwIfCancelled();
            memory.initialize(role.prompt());
            memory.beginQuery(goal);
            memory.add(Message.user(goal), ConversationHistory.Origin.INTERNAL);
            List<Message> request = memory.prepare(List.of());
            for (var usage : memory.drainUsage()) budget.recordUsage(usage);
            if (budget.check() != AgentBudget.ExitReason.NONE) throw new IOException("团队规划预算已用尽");
            budget.beginIteration();
            var reply = client.chatOnce(request, List.of(), StreamSink.NO_OP);
            CancellationContext.throwIfCancelled();
            if (reply.hasToolCalls() || !"stop".equals(reply.finishReason()))
            {
                throw new IOException("规划者未返回完整的无工具计划");
            }
            memory.add(Message.assistant(reply), ConversationHistory.Origin.ASSISTANT);
            return reply.content();
        } finally
        {
            memory.endRun();
        }
    }

    Outcome run(String input, String goal, CancellationToken token)
    {
        return run(input, goal, token, text ->
        {
        });
    }

    Outcome run(String input, String goal, CancellationToken token, java.util.function.Consumer<String> progress)
    {
        if (role == AgentRole.PLANNER) throw new IllegalStateException("规划者只执行一次计划请求");
        var capture = new Evidence(progress);
        var agent = new Agent(client, tools, limits, memory, role.prompt());
        AgentResult result = agent.runInternal(input, goal, token, capture);
        return new Outcome(result, capture.results, capture.commandAttempted, capture.permissionDenied);
    }

    record Outcome(AgentResult result, List<String> evidence, boolean commandAttempted, boolean permissionDenied)
    {
        Outcome
        {
            evidence = List.copyOf(evidence);
        }
    }

    private static final class Evidence implements AgentListener
    {
        private final List<String> results = new ArrayList<>();
        private final java.util.function.Consumer<String> progress;
        private boolean commandAttempted;
        private boolean permissionDenied;

        Evidence(java.util.function.Consumer<String> progress)
        {
            this.progress = progress;
        }

        @Override
        public void onToolBatch(List<cn.edu.sit.agent.llm.ToolCall> calls, boolean parallel)
        {
            progress.accept(AgentListener.describeBatch(calls, parallel));
        }

        @Override
        public void onToolCall(cn.edu.sit.agent.llm.ToolCall call)
        {
            commandAttempted |= "execute_command".equals(call.name());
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
            permissionDenied |= result.error() == ToolExecutionResult.Error.PERMISSION;
            permissionDenied |= result.error() == ToolExecutionResult.Error.APPROVAL_REJECTED;
            if (results.size() == 8) results.remove(0);
            results.add(ToolResultBoundary.wrap(result.name(), "状态 " + result.error().name()
                    + "\n参数 " + TeamStructuredReply.preview(result.argumentsJson(), 300)
                    + "\n结果 " + TeamStructuredReply.preview(result.content(), 700)));
        }
    }
}
