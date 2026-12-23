package cn.edu.sit.agent.mcp;

import cn.edu.sit.agent.mcp.jsonrpc.JsonRpcClient;
import cn.edu.sit.agent.mcp.jsonrpc.JsonRpcException;
import cn.edu.sit.agent.mcp.transport.McpTransport;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class JsonRpcClientTest {
    @Test void pairsOutOfOrderResponsesAndIgnoresNotifications() throws Exception {
        var transport = new Fixture();
        var workers = Executors.newFixedThreadPool(2);
        try (var client = new JsonRpcClient(transport)) {
            var first = workers.submit(() -> client.request("tools/list", object(), deadline()));
            JsonNode request = transport.next();
            var second = workers.submit(() -> client.request("tools/call", object(), deadline()));
            JsonNode other = transport.next();
            transport.receive.accept(object().put("jsonrpc", "2.0").put("method", "notifications/progress"));
            transport.receive.accept(response(other).put("result", "second"));
            transport.receive.accept(response(request).put("result", "first"));
            assertEquals("first", first.get(2, TimeUnit.SECONDS).asText());
            assertEquals("second", second.get(2, TimeUnit.SECONDS).asText());
            client.notify("notifications/initialized", object(), deadline());
            assertFalse(transport.next().has("id"));
        } finally { workers.shutdownNow(); }
    }

    @Test void preservesNumericServerErrorAndKeepsRawTextOutOfDiagnostics() throws Exception {
        var transport = new Fixture();
        var worker = Executors.newSingleThreadExecutor();
        try (var client = new JsonRpcClient(transport)) {
            var call = worker.submit(() -> assertThrows(JsonRpcException.class, () -> client.request("tools/call", object(), deadline())));
            ObjectNode error = response(transport.next());
            error.putObject("error").put("code", -32602).put("message", "upstream-sensitive-text");
            transport.receive.accept(error);
            var result = call.get(2, TimeUnit.SECONDS);
            assertEquals(-32602, result.code());
            assertFalse(result.getMessage().contains("upstream-sensitive-text"));
        } finally { worker.shutdownNow(); }
    }

    @Test void timeoutOrCancellationDoNotConfuseSubsequentCalls() throws Exception {
        var transport = new Fixture();
        var worker = Executors.newSingleThreadExecutor();
        try (var client = new JsonRpcClient(transport)) {
            assertThrows(SocketTimeoutException.class, () -> client.request("test", object(),
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(70)));
            JsonNode timedOut = transport.next();
            var token = new CancellationToken();
            var cancelled = worker.submit(() -> {
                try (var ignored = CancellationContext.bind(token)) {
                    return assertThrows(InterruptedIOException.class, () -> client.request("test", object(), deadline()));
                }
            });
            JsonNode previous = transport.next();
            token.cancel();
            assertNotNull(cancelled.get(2, TimeUnit.SECONDS));
            var next = worker.submit(() -> client.request("test", object(), deadline()));
            JsonNode live = transport.next();
            transport.receive.accept(response(timedOut).put("result", "old timeout"));
            transport.receive.accept(response(previous).put("result", "old cancel"));
            transport.receive.accept(response(live).put("result", "live"));
            assertEquals("live", next.get(2, TimeUnit.SECONDS).asText());
        } finally { worker.shutdownNow(); }
    }

    static long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(4); }
    private static ObjectNode object() { return JsonNodeFactory.instance.objectNode(); }
    private static ObjectNode response(JsonNode request) {
        return object().put("jsonrpc", "2.0").put("id", request.path("id").longValue());
    }

    private static final class Fixture implements McpTransport {
        final BlockingQueue<JsonNode> outgoing = new LinkedBlockingQueue<>();
        Consumer<JsonNode> receive;

        @Override public void start(Consumer<JsonNode> listener, Consumer<IOException> disconnect) { receive = listener; }
        @Override public void send(JsonNode message, long deadline) { outgoing.add(message); }
        @Override public boolean isOpen() { return true; }
        @Override public void close() { }
        JsonNode next() throws InterruptedException {
            var message = outgoing.poll(2, TimeUnit.SECONDS);
            assertNotNull(message);
            return message;
        }
    }
}
