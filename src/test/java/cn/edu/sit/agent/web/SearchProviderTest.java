package cn.edu.sit.agent.web;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.util.Json;
import okhttp3.Request;
import okio.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.edu.sit.agent.web.WebException.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class SearchProviderTest {
    @TempDir Path directory;

    @Test void deepSeekSendsQueryOnlyAndNormalizesOrderedResults() throws Exception {
        var config = AgentConfig.load(directory, Map.of("SEARCH_PROVIDER", "deepseek", "DEEPSEEK_API_KEY", "test-chat-key"));
        var transport = WebFetcherTest.transport(call -> {
            var request = call.request();
            assertEquals("https://api.deepseek.com/v1/tools/search", request.url().toString());
            assertEquals("POST", request.method());
            assertEquals("Bearer test-chat-key", request.header("Authorization"));
            var body = body(request);
            assertEquals(Map.of("query", "Java 17 LTS", "count", 2, "need_content", false),
                    Json.read(body, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { }));
            return WebFetcherTest.response(request, "application/json", """
                    {"results":[
                      {"title":"First","url":"https://example.com/one#intro","snippet":"Short","site_name":"Example"},
                      {"title":"Duplicate","url":"https://example.com/one"},
                      {"title":"Second","url":"https://example.com/two","summary":"Fallback summary"},
                      {"title":"Third","url":"https://example.com/three"}]}
                    """);
        });
        var results = SearchProviderFactory.create(config, transport).search("Java 17 LTS", 2);
        assertEquals(2, results.size());
        assertEquals(new SearchResult(1, "First", "https://example.com/one", "Short", "Example"), results.get(0));
        assertEquals(new SearchResult(2, "Second", "https://example.com/two", "Fallback summary", "example.com"), results.get(1));
    }

    @Test void zhipuUsesDesignatedCredentialAndMapsItsOwnSchema() throws Exception {
        var config = AgentConfig.load(directory, Map.of("SEARCH_PROVIDER", "zhipu", "ZHIPU_SEARCH_API_KEY", "test-search-key",
                "GLM_API_KEY", "test-glm-key", "GLM_BASE_URL", "https://gateway.example/v1"));
        var transport = WebFetcherTest.transport(call -> {
            var request = call.request();
            assertEquals("https://open.bigmodel.cn/api/paas/v4/web_search", request.url().toString());
            assertEquals("Bearer test-search-key", request.header("Authorization"));
            var body = Json.parse(body(request));
            assertEquals("Java 17 LTS", body.path("search_query").asText());
            assertEquals("search_std", body.path("search_engine").asText());
            assertFalse(body.path("search_intent").asBoolean(true));
            return WebFetcherTest.response(request, "application/json", """
                    {"search_result":[{"title":"来源","link":"https://example.org/guide","content":"摘要","media":"媒体"}]}
                    """);
        });
        assertEquals(new SearchResult(1, "来源", "https://example.org/guide", "摘要", "媒体"),
                SearchProviderFactory.create(config, transport).search("Java 17 LTS", 3).get(0));
    }

    @Test void gatewayCredentialsAreNeverReusedForOfficialSearch() throws Exception {
        var config = AgentConfig.load(directory, Map.of("SEARCH_PROVIDER", "deepseek", "LLM_API_KEY", "gateway-key",
                "LLM_BASE_URL", "https://gateway.example/v1"));
        var transport = WebFetcherTest.transport(call -> { throw new AssertionError("No request should be sent"); });
        var error = assertThrows(WebException.class, () -> SearchProviderFactory.create(config, transport).search("Java 17 LTS", 3));
        assertEquals(DENIED, error.reason());
        assertTrue(error.getMessage().contains("DEEPSEEK_SEARCH_API_KEY"));
        assertFalse(error.getMessage().contains("gateway-key"));
    }

    @Test void defaultUsesOfflineStubAndUnknownQueryDoesNotFabricateMatches() throws Exception {
        var config = AgentConfig.load(directory, Map.of("DEEPSEEK_API_KEY", "unused-key"));
        var transport = WebFetcherTest.transport(call -> { throw new AssertionError("Stub must remain offline"); });
        var provider = SearchProviderFactory.create(config, transport);
        assertEquals("stub", provider.name());
        assertEquals(3, provider.search("Java 17 LTS", 3).size());
        assertTrue(provider.search("unrelated search", 3).isEmpty());
    }

    @Test void oversizedInvalidAndRateLimitedResponsesAreFailures() throws Exception {
        var config = AgentConfig.load(directory, Map.of("SEARCH_PROVIDER", "deepseek", "DEEPSEEK_SEARCH_API_KEY", "test-key"));
        var attempts = new AtomicInteger();
        var transport = WebFetcherTest.transport(call -> {
            int attempt = attempts.getAndIncrement();
            String content = switch (attempt) {
                case 0 -> "x".repeat(WebFetcher.MAX_BYTES + 1);
                case 1 -> "{\"private-info\":true}";
                default -> "{\"internal_error\":\"private-info\"}";
            };
            var response = WebFetcherTest.response(call.request(), "application/json", content);
            return attempt == 2 ? response.newBuilder().code(429).build() : response;
        });
        var search = SearchProviderFactory.create(config, transport);
        for (var expected : new WebException.Reason[]{TOO_LARGE, UPSTREAM, RATE_LIMIT}) {
            var failure = assertThrows(WebException.class, () -> search.search("Java 17 LTS", 3));
            assertEquals(expected, failure.reason());
            assertFalse(failure.getMessage().contains("private-info"));
        }
        assertEquals(3, attempts.get());
    }

    private static String body(Request request) throws IOException {
        var buffer = new Buffer();
        request.body().writeTo(buffer);
        return buffer.readUtf8();
    }
}
