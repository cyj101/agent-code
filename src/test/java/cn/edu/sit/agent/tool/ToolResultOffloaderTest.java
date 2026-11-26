package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class ToolResultOffloaderTest {
    @TempDir Path root;

    @Test
    void preservesFullContentMetadataAndReadbackInstructions() throws Exception {
        var offloader = new ToolResultOffloader(new PathGuard(root));
        String text = "line-😀\n".repeat(6000);
        var original = result("echo", "{}", text);
        var output = offloader.apply(original);
        Path file = storedFile(output.content());
        assertEquals(text, Files.readString(file));
        assertTrue(file.startsWith(root.resolve(".agent/tool-outputs")));
        assertEquals("*\n", Files.readString(root.resolve(".agent/tool-outputs/.gitignore")));
        assertEquals(original.id(), output.id());
        assertEquals(original.error(), output.error());
        assertTrue(output.content().contains("\"offset\":1"));
        assertTrue(output.content().length() < 4000);
    }

    @Test
    void ordinaryThresholdAndLowerCommandThresholdAreDistinct() {
        var offloader = new ToolResultOffloader(new PathGuard(root));
        var small = result("echo", "{}", "x".repeat(32000));
        assertSame(small, offloader.apply(small));
        assertTrue(offloader.apply(result("execute_command", "{}", "x".repeat(8001))).content().contains("已转存"));
        assertTrue(offloader.apply(result("echo", "{}", "x".repeat(32001))).content().contains("已转存"));
    }

    @Test
    void explicitRangesAndOffloadFilesAreExemptButLookalikeDirectoriesAreNot() throws Exception {
        var offloader = new ToolResultOffloader(new PathGuard(root), 100);
        String text = "x".repeat(5000);
        for (String args : new String[] {"{\"path\":\"a.txt\",\"offset\":1}", "{\"path\":\"a.txt\",\"limit\":2}",
                "{\"path\":\".agent/tool-outputs/session/file.txt\"}"}) {
            var input = result("read_file", args, text);
            assertSame(input, offloader.apply(input));
        }
        assertTrue(offloader.apply(result("read_file", "{\"path\":\".agent/tool-outputs-evil/file.txt\"}", text)).content().contains("已转存"));
    }

    @Test
    void savedOutputIsReadableWithoutOffloadingAgain() throws Exception {
        ToolRegistry registry = ToolRegistry.forProject(root);
        var saved = new ToolResultOffloader(new PathGuard(root)).apply(result("echo", "{}", "sample\n".repeat(6000)));
        String relative = root.relativize(storedFile(saved.content())).toString();
        var read = registry.execute(new ToolCall("read", "read_file", Json.write(Map.of("path", relative, "offset", 100, "limit", 2))));
        assertTrue(read.successful());
        assertTrue(read.content().contains("100 | sample"));
        assertFalse(read.content().contains("已转存"));
    }

    @Test
    void failureIsExplicitAndDoesNotClaimFullOutputWasSaved() throws Exception {
        Files.writeString(root.resolve(".agent"), "blocking-file");
        var offloader = new ToolResultOffloader(new PathGuard(root));
        var output = offloader.apply(result("echo", "{}", "x".repeat(33000)));
        assertTrue(output.content().contains("完整内容未保存"));
        assertFalse(output.content().contains("文件:"));
        assertEquals("blocking-file", Files.readString(root.resolve(".agent")));
    }

    private Path storedFile(String summary) {
        var matcher = Pattern.compile("(?m)^文件: (.+)$").matcher(summary);
        assertTrue(matcher.find(), summary);
        return root.resolve(matcher.group(1));
    }

    private static ToolExecutionResult result(String name, String args, String text) {
        return new ToolExecutionResult("id", name, args, text, ToolExecutionResult.Error.NONE);
    }
}
