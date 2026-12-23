package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.StreamSink;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.tool.ToolExecutionResult;

import java.util.List;

public interface AgentListener extends StreamSink
{
    AgentListener NO_OP = new AgentListener()
    {
    };

    default void onIteration(long iteration, boolean finalizing)
    {
    }

    @Override
    default void onContentDelta(String delta)
    {
    }

    default void onToolCall(ToolCall call)
    {
    }

    default void onToolBatch(List<ToolCall> calls, boolean parallel)
    {
    }

    default void onToolFinished(ToolExecutionResult result)
    {
    }

    default void onToolResult(ToolExecutionResult result)
    {
    }

    default void onUncertainToolEffects()
    {
    }

    default void onNotice(String message)
    {
    }

    static String describeBatch(List<ToolCall> calls, boolean parallel)
    {
        String names = String.join("、", calls.stream().map(ToolCall::name).toList());
        return (parallel ? "⚡ 并行执行 " + calls.size() + " 个工具 " : "🔗 串行执行 ") + names;
    }
}
