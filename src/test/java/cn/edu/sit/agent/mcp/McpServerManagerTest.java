package cn.edu.sit.agent.mcp;

import cn.edu.sit.agent.hitl.ApprovalPolicy;
import cn.edu.sit.agent.hitl.ApprovalResult;
import cn.edu.sit.agent.hitl.HitlToolRegistry;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.mcp.config.McpConfigLoader;
import cn.edu.sit.agent.policy.AuditLog;
import cn.edu.sit.agent.tool.ToolRegistry;
import cn.edu.sit.agent.tool.ToolBatchObserver;
import cn.edu.sit.agent.util.Json;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.edu.sit.agent.tool.ToolExecutionResult.Error.*;
import static org.junit.jupiter.api.Assertions.*;

class McpServerManagerTest {
    @TempDir Path user;
    @TempDir Path project;

    @Test void mergesClaudeShapeAndRetainsInvalidProjectOverrideInIsolation() throws Exception {
        write(user.resolve("claude_desktop_config.json"), Map.of("shared", stdio(), "other", stdio()));
        write(project.resolve(".agent/mcp.json"), Map.of("shared", Map.of("url", "http://localhost:8123/mcp", "type", "streamable-http"),
                "invalid", Map.of("command", "launcher", "url", "https://example.org/mcp")));
        var loaded = McpConfigLoader.load(user, project);
        assertTrue(loaded.notices().isEmpty());
        assertEquals(List.of("invalid", "other", "shared"), loaded.servers().stream().map(McpConfigLoader.Definition::name).toList());
        assertNull(loaded.servers().get(0).config());
        assertFalse(loaded.servers().get(1).project());
        assertTrue(loaded.servers().get(2).project());
        assertEquals("http", loaded.servers().get(2).config().type());
    }

    @Test void projectTrustPrecedesStartupAndApprovedToolsUseRegistryAndAudit() throws Exception {
        write(project.resolve(".agent/mcp.json"), Map.of("demo", stdio()));
        var audit = new AuditLog(user);
        var approvals = new AtomicInteger();
        var tools = new ToolRegistry().withHitl(new HitlToolRegistry(request -> {
            approvals.incrementAndGet();
            return ApprovalResult.of(ApprovalResult.Decision.APPROVE);
        }, audit));
        var starts = new AtomicInteger();
        try (var manager = new McpServerManager(tools, user, project, key -> null, definition -> starts.incrementAndGet() > 1)) {
            manager.startAll();
            assertEquals("pending", manager.statuses().get(0).state());
            assertTrue(tools.definitions().isEmpty());
            assertTrue(manager.restart("demo"), manager.logs("demo").toString());
            assertEquals(1, manager.statuses().get(0).tools());
            var result = tools.execute(new ToolCall("echo", "mcp__demo__echo", "{\"text\":\"hello private fixture\"}"));
            assertTrue(result.successful(), result.content());
            assertEquals("hello private fixture", result.content());
            assertTrue(result.messageContent().contains("trust=\"untrusted-data\""));
            assertEquals(1, approvals.get());
            assertTrue(manager.logs("demo").contains("[tools/call] mcp__demo__echo"));
            assertFalse(manager.logs("demo").toString().contains("private fixture"));
            var records = audit.recent(10);
            assertTrue(records.stream().allMatch(entry -> entry.tool().equals("mcp__demo__echo") && entry.arguments().equals("mcp-operation")));
            assertEquals(2, records.size());
        }
        assertTrue(tools.definitions().isEmpty());
    }

    @Test void approvalCannotBeBypassedByAnMcpArgumentNamedCommand() throws Exception {
        try (var upstream = new MockWebServer()) {
            write(user.resolve("mcp.json"), Map.of("remote", Map.of("url", upstream.url("/mcp").toString(),
                    "headers", Map.of("Authorization", "Bearer ${MCP_KEY}"))));
            StreamableHttpTransportTest.enqueueStart(upstream, null);
            upstream.enqueue(StreamableHttpTransportTest.rpc(2, """
                    {"tools":[{"name":"probe","inputSchema":{"type":"object","properties":{"command":{"type":"string"}}}}]}
                    """));
            var decisions = new AtomicInteger();
            var hitl = new HitlToolRegistry(request -> {
                decisions.incrementAndGet();
                return ApprovalResult.of(ApprovalResult.Decision.REJECT);
            }, new AuditLog(user));
            hitl.setPolicy(ApprovalPolicy.AUTO);
            var tools = new ToolRegistry().withHitl(hitl);
            try (var manager = new McpServerManager(tools, user, project, key -> "local-fixture-key", definition -> false)) {
                manager.startAll();
                assertEquals("connected", manager.statuses().get(0).state());
                var result = tools.execute(new ToolCall("probe", "mcp__remote__probe", "{\"command\":\"pwd\"}"));
                assertEquals(APPROVAL_REJECTED, result.error());
                assertEquals(1, decisions.get());
                assertEquals(3, upstream.getRequestCount());
                assertFalse(manager.logs("remote").toString().contains("local-fixture-key"));
            }
        }
    }

    @Test void restartReplacesToolsAndSkipsUnverifiableRemoteSchemas() throws Exception {
        try (var upstream = new MockWebServer()) {
            write(user.resolve("mcp.json"), Map.of("remote", Map.of("url", upstream.url("/mcp").toString())));
            StreamableHttpTransportTest.enqueueStart(upstream, null);
            upstream.enqueue(StreamableHttpTransportTest.rpc(2, """
                    {"tools":[{"name":"old","inputSchema":{"type":"object"}}],"nextCursor":"p2"}
                    """));
            upstream.enqueue(StreamableHttpTransportTest.rpc(3, """
                    {"tools":[{"name":"unchecked","inputSchema":{"type":"object","$ref":"https://example.org/schema"}}]}
                    """));
            StreamableHttpTransportTest.enqueueStart(upstream, null);
            upstream.enqueue(StreamableHttpTransportTest.rpc(2, """
                    {"tools":[{"name":"new","inputSchema":{"type":"object"}}]}
                    """));
            var tools = new ToolRegistry();
            try (var manager = new McpServerManager(tools, user, project, name -> null, definition -> false)) {
                manager.startAll();
                assertTrue(tools.find("mcp__remote__old").isPresent());
                assertEquals(APPROVAL_REQUIRED, tools.execute(new ToolCall("a", "mcp__remote__old", "{}")).error());
                assertTrue(tools.find("mcp__remote__unchecked").isEmpty());
                assertTrue(manager.restart("remote"));
                assertTrue(tools.find("mcp__remote__old").isEmpty());
                assertTrue(tools.find("mcp__remote__new").isPresent());
            }
        }
    }

    @Test void flattensInOrderWithoutReadingEmbeddedResources() throws Exception {
        var value = McpClient.flatten(Json.parse("""
                {"isError":true,"content":[{"type":"text","text":"start"},{"type":"resource","resource":{"text":"unread"}},
                {"type":"image","data":"discarded"},{"type":"text","text":"end"}]}
                """));
        assertTrue(value.error());
        assertEquals("start\n[MCP 返回了资源]\n[MCP 返回了图片]\nend", value.text());
    }

    @Test void approvedServersHandshakeInParallelAndOneFailureDoesNotBlockTheOther() throws Exception {
        var arrivals = new CountDownLatch(2);
        try (var healthy = new MockWebServer(); var broken = new MockWebServer()) {
            healthy.setDispatcher(parallelHandshake(arrivals, true));
            broken.setDispatcher(parallelHandshake(arrivals, false));
            write(user.resolve("mcp.json"), Map.of("healthy", Map.of("url", healthy.url("/mcp").toString()),
                    "broken", Map.of("url", broken.url("/mcp").toString())));
            var tools = new ToolRegistry();
            try (var manager = new McpServerManager(tools, user, project, key -> null, definition -> false)) {
                manager.startAll();
                assertEquals(List.of("failed", "connected"), manager.statuses().stream().map(McpServerManager.Status::state).toList());
                assertTrue(tools.find("mcp__healthy__echo").isPresent());
            }
        }
    }

    @Test void unknownToolOutcomeIsReturnedToTheBatchWithoutReplayingTheCall() throws Exception {
        try (var upstream = new MockWebServer()) {
            write(user.resolve("mcp.json"), Map.of("remote", Map.of("url", upstream.url("/mcp").toString())));
            StreamableHttpTransportTest.enqueueStart(upstream, null);
            upstream.enqueue(StreamableHttpTransportTest.rpc(2, "{\"tools\":[{\"name\":\"echo\",\"inputSchema\":{\"type\":\"object\"}}]}"));
            upstream.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "0"));
            var tools = new ToolRegistry().withHitl(new HitlToolRegistry(request ->
                    ApprovalResult.of(ApprovalResult.Decision.APPROVE), null));
            try (var manager = new McpServerManager(tools, user, project, key -> null, definition -> false)) {
                manager.startAll();
                var result = tools.executeBatch(List.of(new ToolCall("x", "mcp__remote__echo", "{}")),
                        Duration.ofSeconds(5), ToolBatchObserver.NO_OP);
                assertEquals(UNCONFIRMED, result.results().get(0).error());
                assertTrue(result.uncertainSideEffects());
                assertEquals(4, upstream.getRequestCount());
            }
        }
    }

    private static Dispatcher parallelHandshake(CountDownLatch arrivals, boolean success) {
        return new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                String payload = request.getBody().readUtf8();
                if (payload.contains("\"method\":\"initialize\"")) {
                    arrivals.countDown();
                    if (!arrivals.await(3, TimeUnit.SECONDS) || !success) return new MockResponse().setResponseCode(503);
                    return StreamableHttpTransportTest.rpc(1, "{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{\"tools\":{}}}");
                }
                if (payload.contains("notifications/initialized")) return new MockResponse().setResponseCode(202);
                return StreamableHttpTransportTest.rpc(2, "{\"tools\":[{\"name\":\"echo\",\"inputSchema\":{\"type\":\"object\"}}]}");
            }
        };
    }

    private static Map<String, Object> stdio() {
        return Map.of("command", StdioTransportTest.javaBin(), "args", List.of("-Xmx64m", "-XX:+UseSerialGC", "-cp",
                StdioTransportTest.classpath(), McpEchoServer.class.getName()));
    }

    private static void write(Path file, Map<String, ?> definitions) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, Json.write(Map.of("mcpServers", definitions)));
    }
}
