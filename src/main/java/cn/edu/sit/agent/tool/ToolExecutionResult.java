package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.util.Map;
import java.util.Objects;

public record ToolExecutionResult(String id, String name, String argumentsJson, String content, Error error) {
    public ToolExecutionResult {
        Objects.requireNonNull(id);
        Objects.requireNonNull(name);
        Objects.requireNonNull(argumentsJson);
        Objects.requireNonNull(content);
        Objects.requireNonNull(error);
    }

    public static ToolExecutionResult of(ToolCall call, String content, Error error) {
        return new ToolExecutionResult(call.id(), call.name(), call.arguments(), content, error);
    }

    public boolean successful() {
        return error == Error.NONE;
    }

    /** Minimal boundary required now; full boundary/offload facilities belong to phase-03. */
    public String messageContent() {
        try {
            String data = Json.write(Map.of("tool", name, "successful", successful(),
                    "error", error.name(), "content", content));
            return "<tool_result trust=\"untrusted-data\">\n"
                    + data.replace("<", "\\u003c").replace(">", "\\u003e") + "\n</tool_result>";
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("Cannot encode tool result");
        }
    }

    public enum Error {
        NONE, UNKNOWN_TOOL, INVALID_ARGUMENT, PERMISSION, EXECUTION_ERROR, CANCELLED, NOT_EXECUTED
    }
}
