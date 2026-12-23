package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.llm.MockClient;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.tool.ToolExecutionResult;
import cn.edu.sit.agent.tool.ToolRegistry;
import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Map;
import java.util.Scanner;

import static org.junit.jupiter.api.Assertions.*;

class WebCommandsTest {
    @TempDir Path directory;

    @Test void offlineReplActuallyCallsTheRegisteredSearchTool() {
        var output = new StringWriter();
        try (var input = new Scanner("搜索 Java 17 的 LTS 支持\nexit\n")) {
            Main.run(AgentConfig.load(directory, Map.of()), input, new PrintWriter(output, true),
                    provider -> new MockClient(0), directory);
        }
        String text = output.toString();
        assertTrue(text.contains("调用 web_search"), text);
        assertTrue(text.contains("[stub] 3 条结果"), text);
        assertTrue(text.contains("以上为离线演示资料"), text);
    }

    @Test void registrationKeepsResultsStructuredAndInsideTheUntrustedBoundary() throws Exception {
        var tools = ToolRegistry.forProject(directory, null, AgentConfig.load(directory, Map.of()));
        var result = tools.execute(new ToolCall("search", "web_search", "{\"query\":\"Java 17 LTS\",\"top_k\":1}"));
        assertTrue(result.successful(), result.content());
        assertEquals(1, Json.parse(result.content()).path("results").size());
        assertTrue(result.messageContent().contains("<tool_result tool=\"web_search\" trust=\"untrusted-data\">"));
        var denied = tools.execute(new ToolCall("fetch", "web_fetch", "{\"url\":\"http://localhost/\"}"));
        assertEquals(ToolExecutionResult.Error.PERMISSION, denied.error(), denied.content());
        var invalid = tools.execute(new ToolCall("empty", "web_search", "{\"query\":\"  \"}"));
        assertEquals(ToolExecutionResult.Error.INVALID_ARGUMENT, invalid.error());
    }
}
