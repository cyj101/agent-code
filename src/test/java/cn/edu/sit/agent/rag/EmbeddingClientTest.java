package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.util.Json;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class EmbeddingClientTest {
    @Test
    void openAiBatchUsesIndexAndPreservesEmptySlots() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(response("""
                    {"data":[{"index":1,"embedding":[3,4]},{"index":0,"embedding":[1,2]}]}
                    """));
            var client = new EmbeddingClient("openai", "test-model", server.url("/v1/").toString(), "test-key");
            var vectors = client.embedAll(Arrays.asList("first", "", "second", null));
            assertArrayEquals(new float[]{1, 2}, vectors.get(0));
            assertArrayEquals(new float[0], vectors.get(1));
            assertArrayEquals(new float[]{3, 4}, vectors.get(2));
            assertArrayEquals(new float[0], vectors.get(3));
            var request = server.takeRequest();
            assertEquals("/v1/embeddings", request.getPath());
            assertEquals("Bearer test-key", request.getHeader("Authorization"));
            assertEquals(Json.parse("[\"first\",\"second\"]"), Json.parse(request.getBody().readUtf8()).path("input"));
        }
    }

    @Test
    void ollamaUsesBatchAndFallsBackOnlyOnMissingEndpoint() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(response("{\"embeddings\":[[1,2],[3,4]]}"));
            var client = new EmbeddingClient("ollama", null, server.url("/").toString(), null);
            assertArrayEquals(new float[]{3, 4}, client.embedAll(List.of("a", "b")).get(1));
            assertEquals("/api/embed", server.takeRequest().getPath());
            server.enqueue(new MockResponse().setResponseCode(404).setBody("{\"error\":\"model not found\"}"));
            assertThrows(IOException.class, () -> client.embed("missing model"));
            assertEquals("/api/embed", server.takeRequest().getPath());
            assertEquals(2, server.getRequestCount());

            server.enqueue(new MockResponse().setResponseCode(404).setBody("404 page not found\n"));
            server.enqueue(response("{\"embedding\":[5,6]}"));
            server.enqueue(response("{\"embedding\":[7,8]}"));
            assertArrayEquals(new float[]{7, 8}, client.embedAll(List.of("old", "another")).get(1));
            assertEquals("/api/embed", server.takeRequest().getPath());
            assertEquals("/api/embeddings", server.takeRequest().getPath());
            assertEquals("/api/embeddings", server.takeRequest().getPath());
        }
    }

    @Test
    void rejectsMalformedExplicitIndicesAndProducesDeterministicDummyVectors() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(response("{\"data\":[{\"index\":0,\"embedding\":[1]},{\"index\":0,\"embedding\":[2]}]}"));
            var remote = new EmbeddingClient("openai", "test", server.url("/v1").toString(), null);
            assertThrows(IOException.class, () -> remote.embedAll(List.of("one", "two")));
        }
        var dummy = new EmbeddingClient(null, null, null, null);
        assertArrayEquals(dummy.embed("Agent.run 主循环"), dummy.embed("Agent.run 主循环"));
        assertFalse(Arrays.equals(dummy.embed("Agent"), dummy.embed("VectorStore")));
    }

    private static MockResponse response(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }
}
