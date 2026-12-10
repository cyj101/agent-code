package cn.edu.sit.agent.agent;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Set;

final class TeamStructuredReply
{
    private static final int MAX_REPLY = 64_000;
    private static final String FENCE = "```";
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private TeamStructuredReply()
    {
    }

    static JsonNode object(String reply) throws IOException
    {
        if (reply == null || reply.isBlank() || reply.length() > MAX_REPLY) throw new IOException("团队回复为空或超长");
        String json = reply.strip();
        if (json.startsWith(FENCE))
        {
            int newline = json.indexOf('\n');
            if (newline < 0 || !json.endsWith("\n" + FENCE)) throw new IOException("JSON 围栏不完整");
            String language = json.substring(FENCE.length(), newline).strip();
            if (!language.isEmpty() && !language.equalsIgnoreCase("json")) throw new IOException("只接受 JSON 围栏");
            json = json.substring(newline + 1, json.length() - FENCE.length());
        }
        JsonNode node;
        try
        {
            node = MAPPER.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid)
        {
            throw new IOException("团队回复必须是单个合法 JSON 对象");
        }
        if (node == null || !node.isObject()) throw new IOException("团队回复必须是 JSON 对象");
        return node;
    }

    static void fields(JsonNode node, Set<String> allowed) throws IOException
    {
        if (!node.isObject()) throw new IOException("任务或回复必须是 JSON 对象");
        var fields = node.fieldNames();
        while (fields.hasNext())
        {
            if (!allowed.contains(fields.next())) throw new IOException("团队回复包含未知字段");
        }
    }

    static String text(JsonNode node, int max) throws IOException
    {
        if (node == null || !node.isTextual() || node.textValue().isBlank() || node.textValue().length() > max)
        {
            throw new IOException("团队回复的文本字段缺失、为空或超长");
        }
        return node.textValue();
    }

    static String preview(String text, int limit)
    {
        if (text.length() <= limit) return text;
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end) + "\n（后续内容已截断）";
    }
}
