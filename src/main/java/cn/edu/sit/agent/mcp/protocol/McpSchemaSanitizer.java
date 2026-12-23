package cn.edu.sit.agent.mcp.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

/** Accepts the schema subset checked by the local argument validator. */
public final class McpSchemaSanitizer {
    private static final Set<String> TYPES = Set.of("object", "array", "string", "integer", "number", "boolean", "null");
    private static final Set<String> ANNOTATIONS = Set.of("$schema", "$id", "title", "examples", "default", "$comment");
    private int nodes;

    private McpSchemaSanitizer() { }

    public static ObjectNode sanitize(JsonNode schema) {
        ObjectNode result = new McpSchemaSanitizer().clean(schema, 0);
        if (result.has("type") && !"object".equals(result.path("type").textValue())) throw invalid();
        result.put("type", "object");
        return result;
    }

    private ObjectNode clean(JsonNode schema, int depth) {
        if (!schema.isObject() || depth > 12 || ++nodes > 256) throw invalid();
        ObjectNode output = JsonNodeFactory.instance.objectNode();
        schema.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            String keyword = entry.getKey();
            switch (keyword) {
                case "properties" -> {
                    if (!value.isObject()) throw invalid();
                    ObjectNode properties = output.putObject(keyword);
                    value.fields().forEachRemaining(property -> {
                        if (property.getKey().isBlank() || property.getKey().length() > 100
                                || property.getKey().chars().anyMatch(Character::isISOControl)) throw invalid();
                        properties.set(property.getKey(), clean(property.getValue(), depth + 1));
                    });
                }
                case "items" -> output.set(keyword, clean(value, depth + 1));
                case "type" -> {
                    if (!value.isTextual() || !TYPES.contains(value.textValue())) throw invalid();
                    output.set(keyword, value);
                }
                case "description" -> {
                    if (!value.isTextual()) throw invalid();
                    output.put(keyword, visibleText(value.textValue(), 300));
                }
                case "required" -> {
                    if (!value.isArray() || value.size() > 64) throw invalid();
                    for (JsonNode name : value) if (!name.isTextual() || name.textValue().length() > 100) throw invalid();
                    output.set(keyword, value.deepCopy());
                }
                case "enum" -> {
                    if (!value.isArray() || value.isEmpty() || value.size() > 64) throw invalid();
                    for (JsonNode choice : value) if (choice.isContainerNode() || choice.isTextual() && choice.textValue().length() > 200) throw invalid();
                    output.set(keyword, value.deepCopy());
                }
                case "additionalProperties" -> {
                    if (!value.isBoolean()) throw invalid();
                    output.set(keyword, value);
                }
                case "minimum", "maximum" -> {
                    if (!value.isNumber()) throw invalid();
                    output.set(keyword, value);
                }
                case "minLength", "maxLength" -> {
                    if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) throw invalid();
                    output.set(keyword, value);
                }
                default -> { if (!ANNOTATIONS.contains(keyword)) throw invalid(); }
            }
        });
        return output;
    }

    public static String visibleText(String text, int limit) {
        int end = Math.min(text.length(), limit);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end).replaceAll("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]", "?");
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("MCP 工具使用了不支持或无效的输入结构。"); }
}
