package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.Map;

/**
 * Strict subset used by built-ins: types, required, properties, enum and bounds.
 */
public final class ToolArgumentValidator
{
    public Map<String, Object> validate(String json, JsonNode schema) throws ToolException
    {
        try
        {
            JsonNode node = Json.parse(json);
            if (node == null || !node.isObject())
            {
                throw invalid("参数必须是 JSON 对象");
            }
            check(node, schema, "$", 0);
            return Json.read(json, new TypeReference<>()
            {
            });
        } catch (IOException e)
        {
            throw invalid("参数不是合法的单个 JSON 对象");
        }
    }

    private void check(JsonNode value, JsonNode schema, String path, int depth) throws ToolException
    {
        if (depth > 32)
        {
            throw invalid("参数嵌套过深");
        }
        String type = schema.path("type").asText("");
        boolean matches = switch (type)
        {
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
        if (!matches)
        {
            throw invalid("参数 " + path + " 类型不符合要求");
        }
        if (schema.has("enum"))
        {
            boolean found = false;
            for (JsonNode option : schema.path("enum"))
            {
                found |= option.equals(value);
            }
            if (!found)
            {
                throw invalid("参数 " + path + " 不在允许的取值内");
            }
        }
        if (value.isNumber())
        {
            if (schema.has("minimum") && value.decimalValue().compareTo(schema.get("minimum").decimalValue()) < 0
                    || schema.has("maximum") && value.decimalValue().compareTo(schema.get("maximum").decimalValue()) > 0)
            {
                throw invalid("参数 " + path + " 超出允许范围");
            }
        }
        if (value.isTextual())
        {
            int length = value.textValue().codePointCount(0, value.textValue().length());
            if (schema.has("minLength") && length < schema.get("minLength").intValue()
                    || schema.has("maxLength") && length > schema.get("maxLength").intValue())
            {
                throw invalid("参数 " + path + " 长度不符合要求");
            }
        }
        if (value.isObject())
        {
            for (JsonNode required : schema.path("required"))
            {
                if (!required.isTextual() || !value.has(required.textValue()))
                {
                    throw invalid("参数缺少必填字段");
                }
            }
            var fields = value.fields();
            while (fields.hasNext())
            {
                var field = fields.next();
                JsonNode child = schema.path("properties").get(field.getKey());
                if (child != null)
                {
                    check(field.getValue(), child, path + "." + field.getKey(), depth + 1);
                } else if (schema.has("additionalProperties") && schema.get("additionalProperties").isBoolean()
                        && !schema.get("additionalProperties").booleanValue())
                {
                    throw invalid("参数包含未声明的字段");
                }
            }
        } else if (value.isArray() && schema.path("items").isObject())
        {
            for (JsonNode child : value)
            {
                check(child, schema.get("items"), path + "[]", depth + 1);
            }
        }
    }

    private static ToolException invalid(String reason)
    {
        return new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, reason + "，请按工具定义修正后重试");
    }
}
