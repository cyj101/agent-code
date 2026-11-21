package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.StreamSink;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.tool.ToolExecutionResult;

public interface AgentListener extends StreamSink {
    AgentListener NO_OP = new AgentListener() { };

    default void onIteration(long iteration, boolean finalizing) { }

    @Override
    default void onContentDelta(String delta) { }

    default void onToolCall(ToolCall call) { }

    default void onToolResult(ToolExecutionResult result) { }

    default void onNotice(String message) { }
}
