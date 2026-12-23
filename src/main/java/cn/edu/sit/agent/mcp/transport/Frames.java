package cn.edu.sit.agent.mcp.transport;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

final class Frames {
    static final int MAX_BYTES = 1024 * 1024;

    private Frames() { }

    static byte[] encode(JsonNode message) throws IOException {
        byte[] bytes = Json.write(message).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("MCP 请求超过大小限制。");
        return bytes;
    }

    static JsonNode decode(byte[] bytes) throws IOException {
        try {
            JsonNode value = Json.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            if (value != null && value.isObject()) return value;
        } catch (IOException invalid) {
            // Some parser errors include snippets from the source frame.
        }
        throw new IOException("MCP 消息不是有效的 UTF-8 JSON 对象。");
    }

    static byte[] line(InputStream input, int maxBytes) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (int next; (next = input.read()) != -1; ) {
            if (next == '\n') return bytes.toByteArray();
            if (bytes.size() >= maxBytes) throw new IOException("MCP 消息超过大小限制。");
            bytes.write(next);
        }
        if (bytes.size() == 0) return null;
        throw new IOException("MCP 流在消息结束前关闭。");
    }
}
