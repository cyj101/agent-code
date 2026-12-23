package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;

import java.util.List;

/**
 * Callbacks run on the batch caller thread.
 */
public interface ToolBatchObserver
{
    ToolBatchObserver NO_OP = new ToolBatchObserver()
    {
    };

    default void onGroup(List<ToolCall> calls, boolean parallel)
    {
    }

    default void onStart(ToolCall call)
    {
    }

    default void onFinish(ToolExecutionResult result)
    {
    }

    default void onResult(ToolExecutionResult result)
    {
    }
}
