package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.agent.AgentListener;
import cn.edu.sit.agent.agent.AgentResult;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.tool.ToolExecutionResult;

import java.io.PrintWriter;
import java.util.List;

/**
 * Renders progress separately from the engine; does not print streamed text twice.
 */
final class ConsoleAgentListener implements AgentListener
{
    private final PrintWriter output;
    private final StringBuilder lastText = new StringBuilder();
    private boolean lineOpen;

    ConsoleAgentListener(PrintWriter output)
    {
        this.output = output;
    }

    @Override
    public void onIteration(long iteration, boolean finalizing)
    {
        endLine();
        lastText.setLength(0);
        output.printf("思考…（第 %d 轮%s）%n", iteration, finalizing ? "，收尾" : "");
    }

    @Override
    public void onContentDelta(String delta)
    {
        if (delta.isEmpty())
        {
            return;
        }
        if (lastText.isEmpty())
        {
            output.print("模型输出：");
        }
        lastText.append(delta);
        output.print(delta);
        output.flush();
        lineOpen = true;
    }

    @Override
    public void onToolBatch(List<ToolCall> calls, boolean parallel)
    {
        onNotice(AgentListener.describeBatch(calls, parallel));
    }

    @Override
    public void onToolCall(ToolCall call)
    {
        endLine();
        output.printf("调用 %s %s%n", call.name(), call.arguments());
    }

    @Override
    public void onToolResult(ToolExecutionResult result)
    {
        endLine();
        output.println("工具结果：" + result.content());
    }

    @Override
    public void onToolFinished(ToolExecutionResult result)
    {
        endLine();
        output.printf("工具结束 %s [%s] %s%n", result.name(), result.id(),
                result.successful() ? "成功" : result.error());
    }

    @Override
    public void onNotice(String message)
    {
        endLine();
        output.println(message);
    }

    void finish(AgentResult result)
    {
        endLine();
        if (result.status() == AgentResult.Status.CANCELLED || result.status() == AgentResult.Status.FAILED
                || lastText.isEmpty() || !result.content().contains(lastText.toString()))
        {
            output.println((result.status() == AgentResult.Status.COMPLETED ? "最终回答：" : "") + result.content());
        }
        if (result.status() == AgentResult.Status.PARTIAL)
        {
            output.println("部分完成：" + result.reason());
        }
    }

    private void endLine()
    {
        if (lineOpen)
        {
            output.println();
            lineOpen = false;
        }
    }
}
