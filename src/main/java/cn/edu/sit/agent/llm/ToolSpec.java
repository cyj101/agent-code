package cn.edu.sit.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/** A tool description and JSON Schema, without an execution implementation. */
public record ToolSpec(String name, String description, JsonNode parameters) {
    public ToolSpec {
        if (Objects.requireNonNull(name, "name").isBlank()) {
            throw new IllegalArgumentException("Tool name must not be blank");
        }
        Objects.requireNonNull(description, "description");
        if (!Objects.requireNonNull(parameters, "parameters").isObject()) {
            throw new IllegalArgumentException("Tool parameters must be a JSON Schema object");
        }
        parameters = parameters.deepCopy();
    }

    @Override
    public JsonNode parameters() {
        return parameters.deepCopy();
    }
}
