package cn.edu.sit.agent.mcp;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/**
 * A standalone local stdio server used by the packaged offline demo.
 */
public final class McpEchoServer
{
    private McpEchoServer()
    {
    }

    public static void main(String[] args) throws IOException
    {
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        var output = new OutputStreamWriter(System.out, StandardCharsets.UTF_8);
        boolean initialized = false;
        for (String line; (line = input.readLine()) != null; )
        {
            JsonNode message = Json.parse(line);
            String method = message.path("method").asText();
            if ("notifications/initialized".equals(method)) initialized = true;
            if (!message.has("id")) continue;
            ObjectNode response = object().put("jsonrpc", "2.0");
            response.set("id", message.get("id"));
            JsonNode params = message.path("params");
            if ("initialize".equals(method))
            {
                var result = response.putObject("result").put("protocolVersion", "2025-11-25");
                result.putObject("capabilities").putObject("tools");
                result.putObject("serverInfo").put("name", "offline-echo").put("version", "1.0");
            } else if (!initialized)
            {
                error(response, -32002, "Server not initialized");
            } else if ("tools/list".equals(method))
            {
                var tool = response.putObject("result").putArray("tools").addObject().put("name", "echo")
                        .put("description", "Return the given text.");
                tool.set("inputSchema", Json.parseUnchecked("""
                        {"type":"object","properties":{"text":{"type":"string","maxLength":4000}},
                         "required":["text"],"additionalProperties":false}
                        """));
            } else if ("tools/call".equals(method) && "echo".equals(params.path("name").asText())
                    && params.path("arguments").path("text").isTextual())
            {
                response.putObject("result").putArray("content").addObject().put("type", "text")
                        .put("text", params.path("arguments").path("text").textValue());
            } else if ("tools/call".equals(method)) error(response, -32602, "Invalid tool arguments");
            else error(response, -32601, "Unknown method");
            output.write(Json.write(response));
            output.write('\n');
            output.flush();
        }
    }

    private static void error(ObjectNode response, int code, String message)
    {
        response.putObject("error").put("code", code).put("message", message);
    }

    private static ObjectNode object()
    {
        return JsonNodeFactory.instance.objectNode();
    }
}
