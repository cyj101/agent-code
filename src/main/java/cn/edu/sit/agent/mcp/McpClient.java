package cn.edu.sit.agent.mcp;

import cn.edu.sit.agent.mcp.jsonrpc.JsonRpcClient;
import cn.edu.sit.agent.mcp.protocol.McpSchemaSanitizer;
import cn.edu.sit.agent.mcp.transport.McpTransport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class McpClient implements AutoCloseable
{
    static final String VERSION = "2025-11-25";
    private static final int MAX_TOOLS = 128;
    private static final int MAX_TEXT = 12000;
    private final JsonRpcClient rpc;
    private boolean supportsTools;

    McpClient(McpTransport transport) throws IOException
    {
        rpc = new JsonRpcClient(transport);
    }

    void initialize(long deadline) throws IOException
    {
        var params = object().put("protocolVersion", VERSION);
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "agent-backend").put("version", "1.0-SNAPSHOT");
        var answer = rpc.request("initialize", params, deadline);
        if (!answer.isObject() || !VERSION.equals(answer.path("protocolVersion").asText()))
            throw new IOException("MCP 服务的协议版本不受支持（需要 " + VERSION + "）。");
        if (!answer.path("capabilities").isObject()) throw new IOException("MCP 握手缺少服务能力。");
        supportsTools = answer.path("capabilities").path("tools").isObject();
        rpc.negotiatedVersion(VERSION);
        rpc.notify("notifications/initialized", object(), deadline);
    }

    record Descriptor(String name, String exposed, String description, JsonNode schema)
    {
    }

    record Discovery(List<Descriptor> tools, int skipped)
    {
    }

    Discovery listTools(String server, long deadline) throws IOException
    {
        var tools = new ArrayList<Descriptor>();
        if (!supportsTools) return new Discovery(List.of(), 0);
        var cursors = new HashSet<String>();
        var names = new HashSet<String>();
        String cursor = null;
        int skipped = 0;
        int count = 0;
        for (int page = 0; page < 8; page++)
        {
            var params = object();
            if (cursor != null) params.put("cursor", cursor);
            var result = rpc.request("tools/list", params, deadline);
            var entries = result.path("tools");
            if (!entries.isArray()) throw new IOException("MCP 工具列表格式无效。");
            for (var tool : entries)
            {
                if (++count > MAX_TOOLS) throw new IOException("MCP 工具数量超过 128 个。");
                String name = tool.path("name").asText("");
                String exposed = "mcp__" + server + "__" + name;
                if (!name.matches("[A-Za-z0-9_-]+") || exposed.length() > 64)
                {
                    skipped++;
                    continue;
                }
                if (!names.add(name)) throw new IOException("MCP 工具列表包含重复工具名。");
                try
                {
                    var schema = McpSchemaSanitizer.sanitize(tool.path("inputSchema"));
                    var description = "外部 MCP 工具。" + McpSchemaSanitizer.visibleText(tool.path("description").asText(""), 400);
                    tools.add(new Descriptor(name, exposed, description, schema));
                } catch (IllegalArgumentException invalid)
                {
                    skipped++;
                }
            }
            var next = result.get("nextCursor");
            if (next == null || next.isNull()) return new Discovery(List.copyOf(tools), skipped);
            if (!next.isTextual() || next.textValue().isBlank() || next.textValue().length() > 1024 || !cursors.add(next.textValue()))
                throw new IOException("MCP 工具列表分页游标无效。");
            cursor = next.textValue();
        }
        throw new IOException("MCP 工具列表分页超过上限。");
    }

    record Output(String text, boolean error)
    {
    }

    Output call(String originalName, JsonNode arguments) throws IOException
    {
        var params = object().put("name", originalName);
        params.set("arguments", arguments);
        return flatten(rpc.request("tools/call", params, System.nanoTime() + TimeUnit.SECONDS.toNanos(45)));
    }

    static Output flatten(JsonNode result) throws IOException
    {
        if (!result.isObject() || !result.path("content").isArray() || result.has("isError") && !result.get("isError").isBoolean())
            throw new IOException("MCP 工具结果格式无效。");
        var text = new StringBuilder();
        for (var item : result.path("content"))
        {
            int space = MAX_TEXT - text.length();
            if (space <= 0) break;
            if (!text.isEmpty())
            {
                text.append('\n');
                space--;
            }
            String part = switch (item.path("type").asText())
            {
                case "text" -> item.path("text").asText("");
                case "image" -> "[MCP 返回了图片]";
                case "resource", "resource_link" -> "[MCP 返回了资源]";
                default -> "[MCP 返回了本阶段不支持的内容类型]";
            };
            text.append(McpSchemaSanitizer.visibleText(part, space));
            if (part.length() > space)
            {
                text.append("\n[MCP 输出已截断]");
                break;
            }
        }
        return new Output(text.toString(), result.path("isError").asBoolean(false));
    }

    boolean isOpen()
    {
        return rpc.isOpen();
    }

    @Override
    public void close()
    {
        rpc.close();
    }

    private static ObjectNode object()
    {
        return JsonNodeFactory.instance.objectNode();
    }
}
