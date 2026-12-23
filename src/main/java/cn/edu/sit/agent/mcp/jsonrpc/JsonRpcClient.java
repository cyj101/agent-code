package cn.edu.sit.agent.mcp.jsonrpc;

import cn.edu.sit.agent.mcp.transport.McpTransport;
import cn.edu.sit.agent.runtime.CancellationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

public final class JsonRpcClient implements AutoCloseable {
    private final McpTransport transport;
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentMap<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();

    public JsonRpcClient(McpTransport transport) throws IOException {
        this.transport = transport;
        transport.start(this::receive, this::disconnect);
    }

    public JsonNode request(String method, JsonNode params, long deadline) throws IOException {
        CancellationContext.throwIfCancelled();
        long id = ids.incrementAndGet();
        var answer = new CompletableFuture<JsonNode>();
        pending.put(id, answer);
        try (var cancel = CancellationContext.onCancel(() -> answer.cancel(false))) {
            transport.send(message(method, params).put("id", id), deadline);
            return answer.get(remaining(deadline), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("MCP 请求已取消。");
        } catch (CancellationException cancelled) {
            throw new InterruptedIOException("MCP 请求已取消。");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof IOException problem) throw problem;
            throw new IOException("MCP 请求失败。");
        } catch (TimeoutException timeout) {
            throw new SocketTimeoutException("MCP 请求超时。");
        } finally {
            pending.remove(id);
        }
    }

    public void notify(String method, JsonNode params, long deadline) throws IOException {
        CancellationContext.throwIfCancelled();
        transport.send(message(method, params), deadline);
    }

    private static ObjectNode message(String method, JsonNode params) {
        return JsonNodeFactory.instance.objectNode().put("jsonrpc", "2.0").put("method", method).set("params", params);
    }

    private void receive(JsonNode message) {
        if (message == null || !message.isObject() || message.has("method")) return;
        JsonNode id = message.path("id");
        if (!id.isIntegralNumber() || !id.canConvertToLong()) return;
        var answer = pending.get(id.longValue());
        if (answer == null) return;
        if (!"2.0".equals(message.path("jsonrpc").asText()) || message.has("result") == message.has("error")) {
            answer.completeExceptionally(new IOException("MCP 响应格式无效。"));
        } else if (message.has("error")) {
            var code = message.path("error").path("code");
            answer.completeExceptionally(code.isIntegralNumber() && code.canConvertToInt()
                    ? new JsonRpcException(code.intValue()) : new IOException("MCP 错误响应缺少有效状态码。"));
        } else answer.complete(message.get("result"));
    }

    private void disconnect(IOException cause) {
        for (var answer : pending.values()) answer.completeExceptionally(cause);
    }

    public boolean isOpen() { return transport.isOpen(); }

    public void negotiatedVersion(String version) { transport.negotiatedVersion(version); }

    public static long remaining(long deadline) throws SocketTimeoutException {
        long remaining = deadline - System.nanoTime();
        if (remaining < TimeUnit.MILLISECONDS.toNanos(1)) throw new SocketTimeoutException("MCP 请求超时。");
        return remaining;
    }

    @Override public void close() {
        disconnect(new IOException("MCP 连接已关闭。"));
        transport.close();
    }
}
