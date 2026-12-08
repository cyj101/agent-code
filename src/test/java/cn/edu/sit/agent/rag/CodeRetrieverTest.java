package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.tool.ToolRegistry;
import cn.edu.sit.agent.util.Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CodeRetrieverTest {
    @TempDir Path temporary;

    @Test
    void hybridPrefersIdentifierHitsLimitsPerFileAndReturnsLocationsThroughTheTool() throws Exception {
        Path project = Files.createDirectory(temporary.resolve("project"));
        Files.writeString(project.resolve("MainLoop.java"), """
                class MainLoop {
                    void run(String name) { /* 主循环 MainLoop startup */ }
                    void run(int count) { /* 主循环 */ }
                    void fallback() { /* MainLoop 主循环 */ }
                }
                """);
        Files.writeString(project.resolve("Topic.md"), "This note mentions MainLoop and the 主循环.");
        var index = new CodeIndex(new PathGuard(project), temporary.resolve("data"),
                new EmbeddingClient("dummy", null, null, null));
        assertEquals(2, index.index().updated());
        var retriever = new CodeRetriever(index);
        var ranked = retriever.search("MainLoop.run 的主循环在哪", 5);
        assertTrue(ranked.indexed());
        assertFalse(ranked.keywordOnly());
        assertEquals(3, ranked.hits().size());
        CodeChunk first = ranked.hits().get(0).chunk();
        assertEquals("method", first.chunkType());
        assertTrue(first.name().startsWith("MainLoop.run("), first.name());
        assertTrue(first.startLine() > 1);
        assertEquals(2, ranked.hits().stream().filter(hit -> hit.chunk().filePath().equals("MainLoop.java")).count());
        assertEquals(ranked, retriever.search("MainLoop.run 的主循环在哪", 5));
        assertTrue(retriever.graph("MainLoop.run").relations().stream().anyMatch(edge -> edge.relationType().equals("contains")));
        var registry = ToolRegistry.forProject(project, retriever);
        var result = registry.execute(new ToolCall("1", "search_code", "{\"query\":\"MainLoop.run\",\"top_k\":1}"));
        assertTrue(result.successful());
        assertEquals(first.filePath(), Json.parse(result.content()).path("results").get(0).path("path").asText());
        assertTrue(result.messageContent().contains("trust=\"untrusted-data\""));
    }

    @Test
    void searchSurvivesAnUnavailableQueryEmbeddingAndExcludesRemovedSources() throws Exception {
        Path project = Files.createDirectory(temporary.resolve("project"));
        Path source = Files.writeString(project.resolve("Config.md"), "Config bootstrap configuration");
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody("{\"embeddings\":[[1,2]]}"));
            server.enqueue(new MockResponse().setResponseCode(500));
            server.enqueue(new MockResponse().setBody("{\"embeddings\":[[1,2]]}"));
            var embedding = new EmbeddingClient("ollama", "stub", server.url("/").toString(), null);
            var index = new CodeIndex(new PathGuard(project), temporary.resolve("data"), embedding);
            var retriever = new CodeRetriever(index);
            assertFalse(retriever.search("Config", 2).indexed());
            assertEquals(0, server.getRequestCount());
            index.index();
            var outcome = retriever.search("Config", 2);
            assertTrue(outcome.keywordOnly());
            assertEquals("Config.md", outcome.hits().get(0).chunk().filePath());
            Files.delete(source);
            assertTrue(retriever.search("Config", 2).hits().isEmpty());
        }
    }

    @Test
    void tokenizesChineseAndCodeIdentifiersAndFiltersCommonQuestionWords() {
        List<String> words = RagQueryTokenizer.tokenize("How is Agent.runInternal 实现的，在哪？");
        assertTrue(words.containsAll(List.of("agent.runinternal", "agent", "run", "internal")));
        assertFalse(words.contains("how"));
        assertFalse(words.contains("的"));
        assertFalse(words.contains("在哪"));
    }
}
