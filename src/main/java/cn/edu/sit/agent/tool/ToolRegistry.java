package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.llm.ToolSpec;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.InterruptedIOException;
import java.nio.file.AccessDeniedException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** Sequential registry; basic argument checks only, without a full Schema engine. */
public final class ToolRegistry {
    private final Map<String, Entry> tools = new TreeMap<>();

    public void register(Tool tool) {
        Objects.requireNonNull(tool);
        if (!tool.name().matches("[A-Za-z_][A-Za-z0-9_-]*")) {
            throw new IllegalArgumentException("Invalid tool name");
        }
        ToolSpec spec = new ToolSpec(tool.name(), tool.description(), tool.parameters());
        if (tools.putIfAbsent(spec.name(), new Entry(tool, spec)) != null) {
            throw new IllegalArgumentException("Tool already registered");
        }
    }

    public Optional<Tool> find(String name) {
        Entry entry = tools.get(name);
        return entry == null ? Optional.empty() : Optional.of(entry.tool());
    }

    public List<ToolSpec> definitions() {
        return tools.values().stream().map(Entry::spec).toList();
    }

    public ToolExecutionResult execute(ToolCall call) throws InterruptedIOException {
        CancellationContext.throwIfCancelled();
        Entry entry = tools.get(call.name());
        if (entry == null) {
            return ToolExecutionResult.of(call, "工具未注册", ToolExecutionResult.Error.UNKNOWN_TOOL);
        }
        Map<String, Object> arguments;
        try {
            JsonNode node = Json.parse(call.arguments());
            if (node == null || !node.isObject() || !validArguments(node, entry.spec().parameters())) {
                return invalid(call);
            }
            arguments = Json.read(call.arguments(), new TypeReference<>() { });
        } catch (java.io.IOException e) {
            return invalid(call);
        }
        try {
            CancellationContext.throwIfCancelled();
            String result = entry.tool().execute(arguments);
            return ToolExecutionResult.of(call, result == null ? "" : result, ToolExecutionResult.Error.NONE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("工具执行被中断，结果未确认");
        } catch (InterruptedIOException e) {
            throw e;
        } catch (AccessDeniedException | SecurityException e) {
            return ToolExecutionResult.of(call, "工具没有所需访问权限", ToolExecutionResult.Error.PERMISSION);
        } catch (IllegalArgumentException e) {
            return invalid(call);
        } catch (Exception e) {
            return ToolExecutionResult.of(call, "工具执行失败", ToolExecutionResult.Error.EXECUTION_ERROR);
        }
    }

    private static ToolExecutionResult invalid(ToolCall call) {
        return ToolExecutionResult.of(call, "参数必须是 JSON 对象，并满足工具的必填字段和类型要求",
                ToolExecutionResult.Error.INVALID_ARGUMENT);
    }

    private static boolean validArguments(JsonNode arguments, JsonNode schema) {
        for (JsonNode required : schema.path("required")) {
            if (!required.isTextual() || !arguments.has(required.textValue())) {
                return false;
            }
        }
        JsonNode properties = schema.path("properties");
        var fields = arguments.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            JsonNode property = properties.path(field.getKey());
            if (property.isMissingNode()) {
                if (schema.has("additionalProperties") && schema.path("additionalProperties").isBoolean()
                        && !schema.path("additionalProperties").booleanValue()) {
                    return false;
                }
                continue;
            }
            JsonNode value = field.getValue();
            boolean valid = switch (property.path("type").asText()) {
                case "string" -> value.isTextual();
                case "integer" -> value.isIntegralNumber();
                case "number" -> value.isNumber();
                case "boolean" -> value.isBoolean();
                case "object" -> value.isObject();
                case "array" -> value.isArray();
                case "null" -> value.isNull();
                case "" -> true;
                default -> false;
            };
            if (!valid) {
                return false;
            }
        }
        return true;
    }

    private record Entry(Tool tool, ToolSpec spec) { }
}
