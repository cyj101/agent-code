package cn.edu.sit.agent.mcp.transport;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.function.Consumer;

public interface McpTransport extends AutoCloseable {
    void start(Consumer<JsonNode> receive, Consumer<IOException> disconnect) throws IOException;

    void send(JsonNode message, long deadline) throws IOException;

    default void negotiatedVersion(String version) { }

    boolean isOpen();

    @Override void close();
}
