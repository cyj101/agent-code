package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LlmClientTest {
    @Test
    void plannerDoesNotRetryTransientHttpFailures() throws Exception {
        for (int i = 0; i < 3; i++) server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        assertThrows(IOException.class, () -> new cn.edu.sit.agent.plan.Planner(client()).createPlan("goal"));
        assertEquals(1, server.getRequestCount());
        JsonNode body = Json.parse(server.takeRequest().getBody().readUtf8());
        assertFalse(body.has("tools"));
        assertEquals(2, body.path("messages").size());
    }
    private static final String TEST_KEY = "phase01-offline-test-key";
    private static final String DONE = "data: [DONE]\n\n";
    private static final LlmRetryPolicy NO_WAIT = new LlmRetryPolicy(3, 0, 0,
            () -> 0.5, millis -> { }, Clock.systemUTC());

    @TempDir
    Path directory;
    private MockWebServer server;
    private OkHttpClient http;

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
        http = new OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(1, TimeUnit.SECONDS).callTimeout(2, TimeUnit.SECONDS).build();
    }

    @AfterEach
    void closeServer() throws IOException {
        server.shutdown();
        http.connectionPool().evictAll();
        http.dispatcher().executorService().shutdown();
    }

    @Test
    void streamsTextAndReasoningAndReadsUsageOnlyEvent() throws Exception {
        String stream = ": heartbeat\n\n" + chunk(Map.of("role", "assistant"), null)
                + chunk(Map.of("reasoning_content", "reason"), null)
                + chunk(Map.of("content", "你好"), null)
                + chunk(Map.of("content", "😀"), "stop")
                + event(Map.of("choices", List.of(), "usage", Map.of("prompt_tokens", 5, "completion_tokens", 7)))
                + DONE;
        server.enqueue(sse(stream));
        List<String> content = new ArrayList<>();
        List<String> reasoning = new ArrayList<>();

        ChatResponse response = client().chat(List.of(Message.user("hello")), List.of(), new StreamSink() {
            @Override
            public void onContentDelta(String delta) { content.add(delta); }

            @Override
            public void onReasoningDelta(String delta) { reasoning.add(delta); }
        });

        assertEquals(List.of("你好", "😀"), content);
        assertEquals(List.of("reason"), reasoning);
        assertEquals("你好😀", response.content());
        assertEquals("reason", response.reasoningContent());
        assertEquals("stop", response.finishReason());
        assertEquals(new Usage(5, 7), response.usage());
        assertFalse(response.hasToolCalls());
    }

    @Test
    void assemblesInterleavedToolCallsByIndexIncludingSparseIndicesAndNameFragments() throws Exception {
        server.enqueue(sse(chunk(Map.of("tool_calls", List.of(
                tool(9, "call-b", "list_", "{\"path\":"),
                tool(0, "call-a", "read_", "{\"file\":"))), null)
                + chunk(Map.of("tool_calls", List.of(
                tool(0, null, "file", "\"中文.java\"}"),
                tool(9, null, "dir", "\".\"}"))), "tool_calls") + DONE));

        ChatResponse response = client().chat(List.of(Message.user("test")), List.of());

        assertEquals(List.of(new ToolCall("call-a", "read_file", "{\"file\":\"中文.java\"}"),
                new ToolCall("call-b", "list_dir", "{\"path\":\".\"}")), response.toolCalls());
        assertEquals("tool_calls", response.finishReason());
    }

    @Test
    void suppliesUniqueLocalIdsAndKeepsRawArguments() throws Exception {
        String stream = chunk(Map.of("tool_calls", List.of(
                tool(0, null, "echo", "not-yet-valid-json"))), "tool_calls") + DONE;
        server.enqueue(sse(stream));
        server.enqueue(sse(stream));

        ToolCall first = client().chat(List.of(Message.user("test")), null).toolCalls().get(0);
        ToolCall second = client().chat(List.of(Message.user("test")), null).toolCalls().get(0);

        assertTrue(first.id().startsWith("call_"));
        assertNotEquals(first.id(), second.id());
        assertEquals("not-yet-valid-json", first.arguments());
    }

    @Test
    void serializesMessagesToolsAndDeepSeekSettingsWithoutPuttingKeyInBody() throws Exception {
        server.enqueue(success("ok"));
        ToolCall call = new ToolCall("call-a", "read_file", "{\"path\":\"a\"}");
        ChatResponse previous = new ChatResponse("", "previous reasoning", List.of(call), "tool_calls", null);
        ToolSpec spec = new ToolSpec("read_file", "读取", Json.parse("{\"type\":\"object\"}"));

        client().chat(List.of(Message.system("system"), Message.user("中文😀"),
                Message.assistant(previous), Message.tool("call-a", "result")), List.of(spec));

        RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
        assertNotNull(request);
        assertEquals("/v1/chat/completions", request.getPath());
        assertEquals("POST", request.getMethod());
        assertEquals("Bearer " + TEST_KEY, request.getHeader("Authorization"));
        assertEquals("text/event-stream", request.getHeader("Accept"));
        assertEquals("application/json; charset=utf-8", request.getHeader("Content-Type"));
        String raw = request.getBody().readUtf8();
        JsonNode body = Json.parse(raw);
        assertFalse(raw.contains(TEST_KEY));
        assertEquals("deepseek-flash", body.path("model").asText());
        assertTrue(body.path("stream").asBoolean());
        assertTrue(body.path("stream_options").path("include_usage").asBoolean());
        assertEquals(0.7, body.path("temperature").asDouble());
        assertEquals("disabled", body.path("thinking").path("type").asText());
        assertEquals("中文😀", body.path("messages").get(1).path("content").asText());
        assertEquals("previous reasoning", body.path("messages").get(2).path("reasoning_content").asText());
        assertEquals("read_file", body.path("messages").get(2).path("tool_calls").get(0)
                .path("function").path("name").asText());
        assertEquals("call-a", body.path("messages").get(3).path("tool_call_id").asText());
        assertEquals("function", body.path("tools").get(0).path("type").asText());
        assertEquals(spec.parameters(), body.path("tools").get(0).path("function").path("parameters"));
    }

    @Test
    void buildsRootEndpointAndOmitsEmptyTools() throws Exception {
        server.enqueue(success("ok"));
        new DeepSeekClient(config(server.url("/").toString()), http, NO_WAIT)
                .chat(List.of(Message.user("test")), List.of());

        RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
        assertNotNull(request);
        assertEquals("/chat/completions", request.getPath());
        assertFalse(Json.parse(request.getBody().readUtf8()).has("tools"));
    }

    @Test
    void supportsMultilineDataCrLfBomAndFinalEventWithoutBlankLine() throws Exception {
        server.enqueue(sse("\uFEFF: heartbeat\r\nevent: message\r\n"
                + "data: {\r\ndata: \"choices\": [{\"delta\": {\"content\": \"ok\"},"
                + "\"finish_reason\": \"stop\"}]}"));

        assertEquals("ok", client().chat(List.of(Message.user("test")), null).content());
    }

    @Test
    void doneSentinelAloneCanCompleteTextWithoutInventingFinishReason() throws Exception {
        server.enqueue(sse(chunk(Map.of("content", "ok"), null) + DONE));

        ChatResponse response = client().chat(List.of(Message.user("test")), null);

        assertEquals("ok", response.content());
        assertNull(response.finishReason());
        assertNull(response.usage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"stop", "length", "content_filter", "aborted", "insufficient_system_resource"})
    void preservesTerminalReasonWithoutDoneSentinel(String reason) throws Exception {
        server.enqueue(sse(chunk(Map.of("content", "partial"), reason)));

        assertEquals(reason, client().chat(List.of(Message.user("test")), null).finishReason());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    void acceptsExplicitEmptyContentFilterButRejectsEmptySuccess() throws Exception {
        server.enqueue(sse(chunk(Map.of(), "content_filter") + DONE));
        assertEquals("content_filter", client().chat(List.of(Message.user("test")), null).finishReason());

        server.enqueue(sse(DONE));
        LlmException failure = assertThrows(LlmException.class,
                () -> client().chat(List.of(Message.user("test")), null));
        assertEquals(LlmFailureClassifier.Category.INVALID_RESPONSE, failure.category());
        assertEquals(2, server.getRequestCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"prompt_tokens\":1}",
            "{\"prompt_tokens\":\"1\",\"completion_tokens\":2}",
            "{\"prompt_tokens\":-1,\"completion_tokens\":2}"})
    void doesNotFabricateMissingOrInvalidUsage(String usage) throws Exception {
        server.enqueue(sse(chunk(Map.of("content", "ok"), "stop")
                + event(Map.of("choices", List.of(), "usage", Json.parse(usage))) + DONE));

        assertNull(client().chat(List.of(Message.user("test")), null).usage());
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 502, 503, 504})
    void retriesTransientHttpStatusWithIdenticalRequest(int status) throws Exception {
        server.enqueue(new MockResponse().setResponseCode(status).setHeader("Retry-After", "0"));
        server.enqueue(success("recovered"));

        assertEquals("recovered", client().chat(List.of(Message.user("test")), null).content());
        assertEquals(2, server.getRequestCount());
        RecordedRequest first = server.takeRequest(2, TimeUnit.SECONDS);
        RecordedRequest second = server.takeRequest(2, TimeUnit.SECONDS);
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(first.getBody().readUtf8(), second.getBody().readUtf8());
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 501})
    void doesNotRetryPermanentHttpErrorsOrExposeResponseBody(int status) {
        server.enqueue(new MockResponse().setResponseCode(status).setBody(TEST_KEY + " secret-response"));

        LlmException failure = assertThrows(LlmException.class,
                () -> client().chat(List.of(Message.user("test")), null));

        assertEquals(status, failure.statusCode());
        assertFalse(failure.toString().contains(TEST_KEY));
        assertFalse(failure.toString().contains("secret-response"));
        assertNull(failure.getCause());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    void stopsAfterThreeTotalAttempts() {
        for (int i = 0; i < 3; i++) {
            server.enqueue(new MockResponse().setResponseCode(503));
        }

        assertThrows(LlmException.class, () -> client().chat(List.of(Message.user("test")), null));
        assertEquals(3, server.getRequestCount());
    }

    @Test
    void retriesConnectionTimeoutBeforeAnyResponse() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        OkHttpClient flaky = http.newBuilder().addInterceptor(chain -> {
            if (calls.getAndIncrement() == 0) {
                throw new SocketTimeoutException("synthetic");
            }
            return chain.proceed(chain.request());
        }).build();
        server.enqueue(success("ok"));

        assertEquals("ok", new DeepSeekClient(config(server.url("/v1/").toString()), flaky, NO_WAIT)
                .chat(List.of(Message.user("test")), null).content());
        assertEquals(2, calls.get());
    }

    @Test
    void retriesRealSocketDisconnectBeforeOutput() throws Exception {
        String largeEvent = chunk(Map.of("content", "x".repeat(8192)), "stop") + DONE;
        server.enqueue(sse(largeEvent).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY));
        server.enqueue(success("recovered"));
        StringBuilder visible = new StringBuilder();

        ChatResponse response = client().chat(List.of(Message.user("test")), null, visible::append);

        assertEquals("recovered", response.content());
        assertEquals("recovered", visible.toString());
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void discardsPreviousAttemptContentWhenNoConsumerWasAttached() throws Exception {
        server.enqueue(sse(chunk(Map.of("content", "discard-me"), null)));
        server.enqueue(success("complete"));

        assertEquals("complete", client().chat(List.of(Message.user("test")), null).content());
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void retriesAfterRoleOnlyStreamAndDoesNotLeakToolFragmentsBetweenAttempts() throws Exception {
        server.enqueue(sse(chunk(Map.of("role", "assistant", "tool_calls", List.of(
                tool(0, "old-id", "old_name", "partial"))), null)));
        server.enqueue(success("complete"));
        StringBuilder visible = new StringBuilder();

        ChatResponse response = client().chat(List.of(Message.user("test")), null, visible::append);

        assertEquals("complete", visible.toString());
        assertFalse(response.hasToolCalls());
        assertEquals(2, server.getRequestCount());
    }

    @Test
    void doesNotReplayAfterContentWasDelivered() throws Exception {
        server.enqueue(sse(chunk(Map.of("content", "visible-half"), null)));
        StringBuilder visible = new StringBuilder();

        LlmException failure = assertThrows(LlmException.class,
                () -> client().chat(List.of(Message.user("test")), null, visible::append));

        assertTrue(failure.getMessage().contains("完成标记前中断"));
        assertEquals("visible-half", visible.toString());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    void doesNotReplayAfterReasoningWasDelivered() throws Exception {
        server.enqueue(sse(chunk(Map.of("reasoning_content", "visible-reasoning"), null)));
        StringBuilder reasoning = new StringBuilder();

        assertThrows(LlmException.class, () -> client().chat(List.of(Message.user("test")), null,
                new StreamSink() {
                    @Override
                    public void onContentDelta(String delta) { }

                    @Override
                    public void onReasoningDelta(String delta) { reasoning.append(delta); }
                }));

        assertEquals("visible-reasoning", reasoning.toString());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    void classifiesErrorsInsideHttp200StreamsWithoutLeakingMessage() throws Exception {
        server.enqueue(sse(event(Map.of("error", Map.of("code", "rate_limit_exceeded", "message", TEST_KEY)))));
        server.enqueue(success("ok"));
        assertEquals("ok", client().chat(List.of(Message.user("test")), null).content());

        server.enqueue(sse(event(Map.of("error", Map.of("code", "invalid_api_key", "message", TEST_KEY)))));
        LlmException failure = assertThrows(LlmException.class,
                () -> client().chat(List.of(Message.user("test")), null));
        assertEquals(LlmFailureClassifier.Category.AUTHENTICATION, failure.category());
        assertFalse(failure.toString().contains(TEST_KEY));
        assertEquals(3, server.getRequestCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{broken-secret", "[]", "{\"choices\":42}", "{\"choices\":[]} {}",
            "{\"choices\":[{\"delta\":{\"content\":{}}}]}",
            "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":-1}]}}]}"})
    void rejectsMalformedProtocolWithoutRetrying(String payload) {
        server.enqueue(sse("data: " + payload + "\n\n" + DONE));

        LlmException failure = assertThrows(LlmException.class,
                () -> client().chat(List.of(Message.user("test")), null));

        assertEquals(LlmFailureClassifier.Category.INVALID_RESPONSE, failure.category());
        assertFalse(failure.toString().contains("secret"));
        assertEquals(1, server.getRequestCount());
    }

    @Test
    void rejectsToolWithoutNameInsteadOfDroppingIt() throws Exception {
        server.enqueue(sse(chunk(Map.of("tool_calls", List.of(tool(0, "id", null, "{}"))), "tool_calls") + DONE));

        LlmException failure = assertThrows(LlmException.class,
                () -> client().chat(List.of(Message.user("test")), null));
        assertEquals(LlmFailureClassifier.Category.INVALID_RESPONSE, failure.category());
    }

    @Test
    void doesNotFollowRedirectsOrSendAnotherRequest() {
        server.enqueue(new MockResponse().setResponseCode(307).setHeader("Location", server.url("/other")));

        assertThrows(LlmException.class, () -> client().chat(List.of(Message.user("test")), null));
        assertEquals(1, server.getRequestCount());
    }

    @Test
    void rejectsReservedImageInputWithoutMakingARequest() {
        Message message = new Message("user", "image", null, null, null,
                List.of(new Message.ImagePart("https://example.com/image.png")));

        assertThrows(LlmException.class, () -> client().chat(List.of(message), null));
        assertEquals(0, server.getRequestCount());
    }

    @Test
    void rejectsInvalidHeaderKeyWithoutLeakingItOrMakingARequest() {
        String invalidKey = "secret\nvalue";
        AgentConfig config = AgentConfig.load(directory,
                Map.of("LLM_API_KEY", invalidKey, "LLM_BASE_URL", server.url("/").toString()));

        LlmException failure = assertThrows(LlmException.class,
                () -> new DeepSeekClient(config, http, NO_WAIT).chat(List.of(Message.user("test")), null));

        assertEquals(LlmFailureClassifier.Category.AUTHENTICATION, failure.category());
        assertFalse(failure.toString().contains("secret"));
        assertNull(failure.getCause());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    void interruptedThreadCannotSendRequest() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(java.io.InterruptedIOException.class,
                    () -> client().chat(List.of(Message.user("test")), null));
            assertEquals(0, server.getRequestCount());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void callbackFailureNeverTriggersReplay() throws Exception {
        server.enqueue(success("visible"));

        assertThrows(IllegalStateException.class,
                () -> client().chat(List.of(Message.user("test")), null,
                        delta -> { throw new IllegalStateException("consumer failure"); }));

        assertEquals(1, server.getRequestCount());
    }

    @Test
    void cancellationInterruptsOnlyItsOwnInFlightCallWithoutRetryingOtherRuns() throws Exception {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        server.enqueue(success("other-run-ok").setBodyDelay(200, TimeUnit.MILLISECONDS));
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        CancellationToken token = new CancellationToken();
        DeepSeekClient shared = client();
        try {
            var cancelled = executor.submit(() -> {
                try (CancellationContext.Scope ignored = CancellationContext.bind(token)) {
                    return assertThrows(java.io.InterruptedIOException.class,
                            () -> shared.chat(List.of(Message.user("cancel-this")), null));
                }
            });
            assertNotNull(server.takeRequest(2, TimeUnit.SECONDS));
            var independent = executor.submit(() -> shared.chat(List.of(Message.user("keep-this")), null));
            assertNotNull(server.takeRequest(2, TimeUnit.SECONDS));
            token.cancel();

            assertNotNull(cancelled.get(2, TimeUnit.SECONDS));
            assertEquals("other-run-ok", independent.get(2, TimeUnit.SECONDS).content());
            assertEquals(2, server.getRequestCount());
        } finally {
            token.cancel();
            executor.shutdownNow();
        }
    }

    private DeepSeekClient client() {
        return new DeepSeekClient(config(server.url("/v1/").toString()), http, NO_WAIT);
    }

    private AgentConfig config(String baseUrl) {
        return AgentConfig.load(directory, Map.of("LLM_API_KEY", TEST_KEY, "LLM_BASE_URL", baseUrl));
    }

    private static MockResponse sse(String stream) {
        return new MockResponse().setHeader("Content-Type", "text/event-stream").setBody(stream);
    }

    private static MockResponse success(String text) throws IOException {
        return sse(chunk(Map.of("content", text), "stop") + DONE);
    }

    private static String event(Object value) throws IOException {
        return "data: " + Json.write(value) + "\n\n";
    }

    private static String chunk(Map<String, Object> delta, String finishReason) throws IOException {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", finishReason);
        return event(Map.of("choices", List.of(choice)));
    }

    private static Map<String, Object> tool(int index, String id, String name, String arguments) {
        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("index", index);
        if (id != null) {
            delta.put("id", id);
        }
        Map<String, Object> function = new LinkedHashMap<>();
        if (name != null) {
            function.put("name", name);
        }
        if (arguments != null) {
            function.put("arguments", arguments);
        }
        delta.put("function", function);
        return delta;
    }
}
