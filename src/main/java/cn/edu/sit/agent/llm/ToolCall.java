package cn.edu.sit.agent.llm;

import java.util.Objects;

/** Arguments are raw JSON text, to be validated before any future tool execution. */
public record ToolCall(String id, String name, String arguments) {
    public ToolCall {
        if (Objects.requireNonNull(id, "id").isBlank()
                || Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Tool call ID and name must not be blank");
        }
        Objects.requireNonNull(arguments, "arguments");
    }
}
