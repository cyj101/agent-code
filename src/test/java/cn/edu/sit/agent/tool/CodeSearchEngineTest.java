package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CodeSearchEngineTest {
    @TempDir Path project;

    @Test
    void globsIncludeRootFilesAndRespectScope() throws Exception {
        Files.writeString(project.resolve("Root.java"), "class Root {}");
        Files.createDirectories(project.resolve("src/nested"));
        Files.writeString(project.resolve("src/nested/Inner.java"), "class Inner {}");
        Files.createDirectory(project.resolve("target"));
        Files.writeString(project.resolve("target/Generated.java"), "class Generated {}");
        var registry = ToolRegistry.forProject(project);
        var result = execute(registry, "glob_files", Map.of("pattern", "**/*.java"));
        assertEquals(2, result.path("paths").size());
        assertEquals("Root.java", result.path("paths").get(0).asText());
        assertEquals("src/nested/Inner.java", result.path("paths").get(1).asText());
        assertFalse(result.path("partial").asBoolean());
        assertTrue(execute(registry, "glob_files", Map.of("pattern", "*.java", "max_results", 1))
                .path("partial").asBoolean());
        assertEquals(ToolExecutionResult.Error.PERMISSION, registry.execute(new ToolCall("x", "glob_files",
                """
                {"pattern":"*","path":".."}
                """)).error());
    }

    @Test
    void JavaFallbackHasPerFileAndOverallLimitsAndReadSuggestions() throws Exception {
        Files.writeString(project.resolve("a.txt"), "padding\n".repeat(29) + "NEEDLE\nneedle\nneedle\n");
        Files.writeString(project.resolve("b.txt"), "needle\nneedle\n");
        var engine = new RipgrepCodeSearchEngine("missing-rg-for-test", Duration.ofSeconds(1),
                new JavaCodeSearchEngine(Duration.ofSeconds(2)));
        var registry = new ToolRegistry();
        registry.register(new GrepCodeTool(new PathGuard(project), engine));
        var perFile = execute(registry, "grep_code", Map.of("pattern", "needle", "case_sensitive", false,
                "head_limit", 2, "context_lines", 1));
        var overall = execute(registry, "grep_code", Map.of("pattern", "needle", "case_sensitive", false,
                "head_limit", 2, "max_results", 3));

        assertEquals("java", perFile.path("engine").asText());
        assertEquals(4, perFile.path("matches").size());
        assertTrue(perFile.path("partial").asBoolean());
        assertTrue(perFile.path("partial_reasons").toString().contains("head_limit"));
        assertEquals(3, overall.path("matches").size());
        assertTrue(overall.path("partial_reasons").toString().contains("max_results"));
        var match = java.util.stream.StreamSupport.stream(perFile.path("matches").spliterator(), false)
                .filter(hit -> hit.path("path").asText().equals("a.txt")).findFirst().orElseThrow();
        assertEquals(29, match.path("context").get(0).path("line").asInt());
        var read = java.util.stream.StreamSupport.stream(perFile.path("suggested_reads").spliterator(), false)
                .filter(suggestion -> suggestion.path("path").asText().equals("a.txt")).findFirst().orElseThrow();
        assertEquals(10, read.path("offset").asInt());
        assertEquals(80, read.path("limit").asInt());
    }

    @Test
    void builtInGrepSkipsBinaryOversizedAndPrivateFilesInEitherEngine() throws Exception {
        Files.writeString(project.resolve("matched.txt"), "before\r\n--needle\r\nafter\r\n");
        Files.write(project.resolve("binary.txt"), "--needle\n".concat(String.valueOf((char) 0)).getBytes());
        Files.writeString(project.resolve(".env"), "--needle");
        try (var large = new RandomAccessFile(project.resolve("large.txt").toFile(), "rw")) {
            large.writeBytes("--needle\n");
            large.setLength(2L * 1024 * 1024 + 1);
        }
        var result = execute(ToolRegistry.forProject(project), "grep_code",
                Map.of("pattern", "--needle", "glob", "**/*.txt", "context_lines", 1));
        assertEquals(1, result.path("matches").size(), result.toString());
        var hit = result.path("matches").get(0);
        assertEquals("matched.txt", hit.path("path").asText());
        assertEquals(2, hit.path("line").asInt());
        assertEquals("--needle", hit.path("text").asText());
        assertEquals(2, hit.path("context").size());
    }

    @Test
    void outputBudgetIncludesMetadataAndKeepsFirstLocation() throws Exception {
        Files.writeString(project.resolve("a.txt"), "needle " + "x".repeat(3000));
        var registry = ToolRegistry.forProject(project);
        var raw = registry.execute(new ToolCall("x", "grep_code", "{\"pattern\":\"needle\",\"max_chars\":1000}"));
        assertTrue(raw.successful());
        assertTrue(raw.content().length() <= 1000);
        var out = Json.parse(raw.content());
        assertTrue(out.path("partial").asBoolean());
        assertTrue(out.path("partial_reasons").toString().contains("max_chars"));
        assertEquals(1, out.path("matches").get(0).path("line").asInt());
        assertEquals("a.txt", out.path("suggested_reads").get(0).path("path").asText());
    }

    @Test
    void unindexedSearchSuggestsLiveTools() throws Exception {
        var result = execute(ToolRegistry.forProject(project), "search_code", Map.of("query", "主循环"));
        assertFalse(result.path("indexed").asBoolean());
        assertTrue(result.path("message").asText().contains("glob_files / grep_code"));
    }

    private static com.fasterxml.jackson.databind.JsonNode execute(ToolRegistry registry, String name, Map<String, ?> args)
            throws Exception {
        var result = registry.execute(new ToolCall("x", name, Json.write(args)));
        assertTrue(result.successful(), result.content());
        return Json.parse(result.content());
    }
}
