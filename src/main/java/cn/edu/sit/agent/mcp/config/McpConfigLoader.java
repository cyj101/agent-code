package cn.edu.sit.agent.mcp.config;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class McpConfigLoader {
    private static final int MAX_BYTES = 256 * 1024;

    private McpConfigLoader() { }

    public record Definition(String name, boolean project, McpServerConfig config, String error) { }
    public record Loaded(List<Definition> servers, List<String> notices) { }

    public static Loaded load(Path userRoot, Path workspace) {
        var merged = new TreeMap<String, Definition>();
        var notices = new ArrayList<String>();
        if (userRoot != null) readScope(userRoot, false, merged, notices);
        readScope(workspace.resolve(".agent"), true, merged, notices);
        return new Loaded(List.copyOf(merged.values()), List.copyOf(notices));
    }

    private static void readScope(Path root, boolean project, Map<String, Definition> merged, List<String> notices) {
        String scope = project ? "项目级" : "用户级";
        try {
            if (Files.isSymbolicLink(root)) throw new IOException();
            Path primary = root.resolve("mcp.json");
            Path file = Files.notExists(primary, LinkOption.NOFOLLOW_LINKS) ? root.resolve("claude_desktop_config.json") : primary;
            if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return;
            JsonNode servers;
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new IOException();
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (text.startsWith("\ufeff")) text = text.substring(1);
                var node = Json.parse(text);
                if (node == null || !node.isObject()) throw new IOException();
                servers = node.path("mcpServers");
            }
            if (!servers.isObject() || servers.size() > 32) throw new IOException();
            servers.fields().forEachRemaining(entry -> {
                String name = entry.getKey();
                if (!name.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,39}") || name.contains("__")) {
                    notices.add(scope + " MCP 配置含有无效服务名，已跳过该条目。");
                    return;
                }
                try {
                    merged.put(name, new Definition(name, project, parse(entry.getValue()), null));
                } catch (IllegalArgumentException invalid) {
                    merged.put(name, new Definition(name, project, null, invalid.getMessage()));
                }
            });
        } catch (IOException | SecurityException failure) {
            notices.add(scope + " MCP 配置无法读取，需要 UTF-8 JSON 和 mcpServers 对象。");
        }
    }

    private static McpServerConfig parse(JsonNode node) {
        if (!node.isObject()) throw new IllegalArgumentException("MCP 服务配置需要 JSON 对象。");
        var config = new McpServerConfig(text(node.get("command")), array(node.get("args")), pairs(node.get("env")),
                text(node.get("url")), pairs(node.get("headers")));
        String type = text(node.get("type"));
        if (type != null && !type.equals(config.type()) && !(type.equals("streamable-http") && config.type().equals("http")))
            throw new IllegalArgumentException("MCP 传输类型与命令或地址不符，支持 stdio 和 http。");
        return config;
    }

    private static String text(JsonNode node) {
        if (node == null) return null;
        if (!node.isTextual() || node.textValue().length() > 8192 || node.textValue().indexOf('\0') >= 0)
            throw new IllegalArgumentException("MCP 配置文本无效。");
        return node.textValue();
    }

    private static List<String> array(JsonNode node) {
        if (node == null) return List.of();
        if (!node.isArray() || node.size() > 64) throw new IllegalArgumentException("MCP 参数需要字符串数组。");
        var result = new ArrayList<String>();
        node.forEach(value -> result.add(text(value)));
        return result;
    }

    private static Map<String, String> pairs(JsonNode node) {
        if (node == null) return Map.of();
        if (!node.isObject() || node.size() > 32) throw new IllegalArgumentException("MCP 环境变量与请求头需要字符串对象。");
        var result = new LinkedHashMap<String, String>();
        node.fields().forEachRemaining(entry -> result.put(entry.getKey(), text(entry.getValue())));
        return result;
    }
}
