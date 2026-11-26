package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class FileToolsTest {
    @TempDir Path root;

    @Test
    void writesCreatesParentsAndReadsUtf8RangesWithLineNumbers() throws Exception {
        ToolRegistry registry = ToolRegistry.forProject(root);
        assertTrue(execute(registry, "write_file", Map.of("path", "nested/a.txt", "content", "一\r\n二😀\r\n三\n")).successful());
        var read = execute(registry, "read_file", Map.of("path", "nested/a.txt", "offset", 2, "limit", 1));
        assertTrue(read.content().contains("2 | 二😀"));
        assertTrue(read.content().contains("offset=3"));
        assertFalse(read.content().contains("1 |"));
        assertTrue(execute(registry, "read_file", Map.of("path", "nested/a.txt", "offset", 20)).content().contains("超出范围"));
    }

    @Test
    void defaultReadCapsAtTwoThousandLinesAndReportsMissingOrInvalidText() throws Exception {
        Files.writeString(root.resolve("many.txt"), "line\n".repeat(2001));
        ToolRegistry registry = ToolRegistry.forProject(root);
        var read = execute(registry, "read_file", Map.of("path", "many.txt"));
        assertTrue(read.content().contains("2000 | line"));
        assertTrue(read.content().contains("offset=2001"));
        assertFalse(read.content().contains("2001 |"));
        assertEquals(ToolExecutionResult.Error.NOT_FOUND, execute(registry, "read_file", Map.of("path", "missing")).error());
        Files.write(root.resolve("bad.txt"), new byte[] {(byte) 0xc3, (byte) 0x28});
        assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT, execute(registry, "read_file", Map.of("path", "bad.txt")).error());
    }

    @Test
    void rejectsInvalidRangesAndTypesWithoutCoercing() throws Exception {
        ToolRegistry registry = ToolRegistry.forProject(root);
        for (Object offset : new Object[] {0, -1, "1", 2147483648L}) {
            assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT,
                    execute(registry, "read_file", Map.of("path", "x", "offset", offset)).error());
        }
        assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT,
                execute(registry, "read_file", Map.of("path", "x", "limit", 2001)).error());
        assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT,
                execute(registry, "create_project", Map.of("name", "app", "type", "unknown")).error());
    }

    @Test
    void fiveMegabyteLimitUsesUtf8BytesAndDoesNotOverwriteOnFailure() throws Exception {
        ToolRegistry registry = ToolRegistry.forProject(root);
        Files.writeString(root.resolve("a.txt"), "original");
        String tooLarge = "中".repeat(FileAccess.MAX_WRITE_BYTES / 3 + 1);
        assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT,
                execute(registry, "write_file", Map.of("path", "a.txt", "content", tooLarge)).error());
        assertEquals("original", Files.readString(root.resolve("a.txt")));
        assertTrue(execute(registry, "write_file", Map.of("path", "at-limit.txt", "content", "x".repeat(FileAccess.MAX_WRITE_BYTES))).successful());
        assertEquals(FileAccess.MAX_WRITE_BYTES, Files.size(root.resolve("at-limit.txt")));
        try (var entries = Files.list(root)) { assertTrue(entries.noneMatch(p -> p.getFileName().toString().startsWith(".agent-write-"))); }
    }

    @Test
    void editReportsDiffAndDoesNotWriteOnAmbiguity() throws Exception {
        Files.writeString(root.resolve("a.txt"), "\uFEFFhello\r\nsame\r\nsame\r\n", StandardCharsets.UTF_8);
        ToolRegistry registry = ToolRegistry.forProject(root);
        var failed = execute(registry, "edit_file", Map.of("path", "a.txt", "old_text", "same", "new_text", "new"));
        assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT, failed.error());
        assertTrue(failed.content().contains("出现多次"));
        assertTrue(Files.readString(root.resolve("a.txt")).contains("same\r\nsame"));
        var result = execute(registry, "edit_file", Map.of("path", "a.txt", "old_text", "same", "new_text", "new", "replace_all", true));
        assertTrue(result.successful());
        assertTrue(result.content().contains("-same\n+new"));
        assertEquals("\uFEFFhello\r\nnew\r\nnew\r\n", Files.readString(root.resolve("a.txt")));
    }

    @Test
    void concurrentEditsDoNotLoseEitherChange() throws Exception {
        Files.writeString(root.resolve("a.txt"), "A=1\nB=1\n");
        ToolRegistry registry = ToolRegistry.forProject(root);
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> { start.await(); return execute(registry, "edit_file",
                    Map.of("path", "a.txt", "old_text", "A=1", "new_text", "A=2")); });
            var second = executor.submit(() -> { start.await(); return execute(registry, "edit_file",
                    Map.of("path", "a.txt", "old_text", "B=1", "new_text", "B=2")); });
            start.countDown();
            assertTrue(first.get(5, TimeUnit.SECONDS).successful());
            assertTrue(second.get(5, TimeUnit.SECONDS).successful());
            assertEquals("A=2\nB=2\n", Files.readString(root.resolve("a.txt")));
        } finally { executor.shutdownNow(); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "python", "node"})
    void createsMinimalProjectWithoutOverwritingExistingDirectory(String type) throws Exception {
        ToolRegistry registry = ToolRegistry.forProject(root);
        assertTrue(execute(registry, "create_project", Map.of("name", "app", "type", type)).successful());
        assertTrue(Files.exists(root.resolve("app/.gitignore")));
        Path expected = root.resolve(switch (type) { case "java" -> "app/pom.xml"; case "python" -> "app/main.py"; default -> "app/package.json"; });
        assertTrue(Files.isRegularFile(expected));
        String original = Files.readString(expected);
        assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT, execute(registry, "create_project", Map.of("name", "app", "type", type)).error());
        assertEquals(original, Files.readString(expected));
    }

    private static ToolExecutionResult execute(ToolRegistry registry, String name, Map<String, Object> args) throws Exception {
        return registry.execute(new ToolCall("id", name, Json.write(args)));
    }
}
