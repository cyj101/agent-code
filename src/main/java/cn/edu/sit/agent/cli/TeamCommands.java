package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.agent.AgentOrchestrator;
import cn.edu.sit.agent.agent.AgentResult;
import cn.edu.sit.agent.agent.TeamExecutionObserver;
import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.llm.Message;
import cn.edu.sit.agent.memory.ConversationHistory;
import cn.edu.sit.agent.memory.MemoryManager;
import cn.edu.sit.agent.plan.Task;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.ToolRegistry;

import java.io.PrintWriter;

final class TeamCommands
{
    private TeamCommands()
    {
    }

    static AgentResult.Status run(String goal, LlmClient client, ToolRegistry tools,
                                  MemoryManager memory, PrintWriter output, CancellationToken token)
    {
        var result = new AgentOrchestrator(client, tools, memory)
                .run(goal, token, event -> print(event, output));

        StringBuilder summary = new StringBuilder(result.message());
        output.println("📋 最终报告");
        output.println(result.message());
        for (var task : result.tasks())
        {
            String title = task.id() + " " + switch (task.status())
            {
                case COMPLETED -> "已通过";
                case FAILED -> "未通过";
                case SKIPPED -> "已跳过";
                default -> task.status().name();
            };
            output.println(title);
            if (!task.reason().isEmpty()) output.println("  " + task.reason());
            if (!task.content().isEmpty())
            {
                if (task.status() != Task.TaskStatus.COMPLETED) output.println("  待核实结果");
                output.println(task.content());
            }
            summary.append('\n').append(title);
            if (!task.reason().isEmpty()) summary.append(" ").append(preview(task.reason(), 160));
            if (task.status() == Task.TaskStatus.COMPLETED)
            {
                summary.append(" ").append(preview(task.content(), 300));
            }
        }
        memory.add(Message.user(goal), ConversationHistory.Origin.USER);
        memory.add(Message.assistant(preview(summary.toString(), 4000)), ConversationHistory.Origin.ASSISTANT);
        memory.endRun();
        return result.status();
    }

    private static void print(TeamExecutionObserver.Event event, PrintWriter out)
    {
        String task = event.taskId().isEmpty() ? "" : " [" + event.taskId() + "]";
        String attempt = event.attempt() > 1 ? "（第 " + event.attempt() + " 次）" : "";
        String label = switch (event.kind())
        {
            case PLAN_READY -> "🧭 规划者";
            case WORKER_STARTED, WORKER_REPORTED -> "⚙️ 工作者";
            case REVIEW_STARTED, REVIEW_APPROVED, REWORK -> "🧑‍⚖️ 审查者";
            case TASK_FAILED -> "⚠️ 未通过";
            case TASK_SKIPPED -> "⏭️ 跳过";
            case TOOL_PROGRESS -> "🔧 工具";
        };
        String detail = event.kind() == TeamExecutionObserver.Kind.REWORK
                ? "要求返工。 " + preview(event.detail(), 600) : event.detail();
        out.println(label + task + attempt + " " + detail);
    }

    private static String preview(String text, int limit)
    {
        if (text.length() <= limit) return text;
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end) + "…";
    }
}
