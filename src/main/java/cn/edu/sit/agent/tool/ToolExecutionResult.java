package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;

import java.util.Objects;

public record ToolExecutionResult(String id, String name, String argumentsJson, String content, Error error)
{
    public ToolExecutionResult
    {
        Objects.requireNonNull(id);
        Objects.requireNonNull(name);
        Objects.requireNonNull(argumentsJson);
        Objects.requireNonNull(content);
        Objects.requireNonNull(error);
    }

    public static ToolExecutionResult of(ToolCall call, String content, Error error)
    {
        return new ToolExecutionResult(call.id(), call.name(), call.arguments(), content, error);
    }

    public boolean successful()
    {
        return error == Error.NONE;
    }

    public String messageContent()
    {
        return ToolResultBoundary.wrap(this);
    }

    public enum Error
    {
        NONE, UNKNOWN_TOOL, INVALID_ARGUMENT, PERMISSION, NOT_FOUND, EXECUTION_ERROR, TIMEOUT,
        NON_ZERO_EXIT, CANCELLED, NOT_EXECUTED, APPROVAL_REQUIRED, APPROVAL_REJECTED, UNCONFIRMED
    }
}
