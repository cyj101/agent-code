package cn.edu.sit.agent.mcp;

import cn.edu.sit.agent.mcp.transport.StreamableHttpTransport;
import cn.edu.sit.agent.util.Json;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StreamableHttpTransportTest {
    @Test void carriesNegotiatedHeadersAcrossJsonAndSseAndDeletesTheSessionOnClose() throws Exception {
        try (var server = new MockWebServer()) {
            enqueueStart(server, "fixture-session");
            server.enqueue(new MockResponse().setHeader("Content-Type", "text/event-stream").setBody("""
                    : heartbeat

                    data: {"jsonrpc":"2.0","method":"notifications/progress","params":{}}

                    data: {"jsonrpc":"2.0","id":2,
                    data: "result":{"tools":[{"name":"echo","inputSchema":{"type":"object"}}]}}

                    """));
            server.enqueue(rpc(3, """
                    {"content":[{"type":"text","text":"hello"},{"type":"image","data":"unused"}]}
                    """));
            server.enqueue(new MockResponse().setResponseCode(204));
            try (var client = new McpClient(new StreamableHttpTransport(server.url("/mcp"), Map.of("Authorization", "Bearer fixture")))) {
                client.initialize(JsonRpcClientTest.deadline());
                assertEquals("mcp__test__echo", client.listTools("test", JsonRpcClientTest.deadline()).tools().get(0).exposed());
                assertEquals("hello\n[MCP 返回了图片]", client.call("echo", Json.parse("{}")).text());
            }
            var initialize = next(server);
            assertEquals("initialize", method(initialize));
            assertNull(initialize.getHeader("Mcp-Session-Id"));
            assertNull(initialize.getHeader("MCP-Protocol-Version"));
            var notification = next(server);
            assertEquals("notifications/initialized", method(notification));
            assertSession(notification);
            var list = next(server);
            assertEquals("tools/list", method(list));
            assertSession(list);
            var call = next(server);
            assertEquals("tools/call", method(call));
            assertSession(call);
            var deletion = next(server);
            assertEquals("DELETE", deletion.getMethod());
            assertSession(deletion);
        }
    }

    @Test void expiredSessionDoesNotReplayAnUnconfirmedCall() throws Exception {
        try (var server = new MockWebServer()) {
            enqueueStart(server, "fixture-session");
            server.enqueue(new MockResponse().setResponseCode(404));
            try (var client = new McpClient(new StreamableHttpTransport(server.url("/mcp"), Map.of()))) {
                client.initialize(JsonRpcClientTest.deadline());
                assertThrows(IOException.class, () -> client.call("echo", Json.parse("{}")));
                assertFalse(client.isOpen());
                assertThrows(IOException.class, () -> client.call("echo", Json.parse("{}")));
            }
            assertEquals(3, server.getRequestCount());
        }
    }

    @Test void rejectsRedirectsAndMismatchedResponseIds() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(307).setHeader("Location", "/redirect"));
            try (var client = new McpClient(new StreamableHttpTransport(server.url("/mcp"), Map.of()))) {
                assertThrows(IOException.class, () -> client.initialize(JsonRpcClientTest.deadline()));
            }
            assertEquals(1, server.getRequestCount());
            server.enqueue(rpc(99, "{}"));
            try (var client = new McpClient(new StreamableHttpTransport(server.url("/mcp"), Map.of()))) {
                assertThrows(IOException.class, () -> client.initialize(JsonRpcClientTest.deadline()));
            }
        }
    }

    static void enqueueStart(MockWebServer server, String session) {
        var handshake = rpc(1, """
                {"protocolVersion":"2025-11-25","capabilities":{"tools":{}},"serverInfo":{"name":"local-test","version":"1"}}
                """);
        if (session != null) handshake.setHeader("Mcp-Session-Id", session);
        server.enqueue(handshake);
        server.enqueue(new MockResponse().setResponseCode(202));
    }

    static MockResponse rpc(int id, String result) {
        return new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + result + "}");
    }

    private static RecordedRequest next(MockWebServer server) throws InterruptedException {
        var request = server.takeRequest(2, TimeUnit.SECONDS);
        assertNotNull(request);
        return request;
    }

    private static String method(RecordedRequest request) throws Exception {
        return Json.parse(request.getBody().readUtf8()).path("method").asText();
    }

    private static void assertSession(RecordedRequest request) {
        assertEquals("fixture-session", request.getHeader("Mcp-Session-Id"));
        assertEquals("2025-11-25", request.getHeader("MCP-Protocol-Version"));
        assertEquals("Bearer fixture", request.getHeader("Authorization"));
    }
}
