package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.llm.LlmClientFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Scanner;
import static org.junit.jupiter.api.Assertions.*;

class RagCommandsTest {
    @TempDir Path temporary;

    @Test
    void offlineIndexSearchAndGraphWorkThroughTheReplAndAcrossRestarts() throws Exception {
        Path project = Files.createDirectory(temporary.resolve("project"));
        Path data = temporary.resolve("app");
        Files.writeString(project.resolve("Agent.java"), """
                class Agent {
                    void run(String input) {
                        while (!input.isEmpty()) {
                            runStep();
                            input = "";
                        }
                    }
                    void runStep() {}
                }
                """);
        String output = run(project, data, "help\n/search Agent\n/index\n/index\n/search Agent 的主循环在哪\n/graph Agent\nexit\n");
        assertTrue(output.contains("/index · /search"), output);
        assertTrue(output.contains("当前项目还没有可用的代码索引"), output);
        assertTrue(output.contains("解析 1 个 Java 文件"), output);
        assertTrue(output.contains("更新 0，未变 1"), output);
        var firstMethod = output.lines().filter(line -> line.contains("[method:")).findFirst().orElseThrow();
        assertTrue(firstMethod.contains("[method:Agent.run(String)] Agent.java:2-7"), output);
        assertTrue(output.contains("Agent ├─ contains ──> Agent.run(String)"), output);
        var restarted = run(project, data, "/search Agent.run\n/graph Agent.run\nexit\n");
        assertTrue(restarted.contains("[method:Agent.run(String)] Agent.java:2-7"), restarted);
        assertTrue(restarted.contains("Agent.run(String) ├─ calls ──> runStep"), restarted);
    }

    private static String run(Path project, Path data, String commands) {
        AgentConfig config = AgentConfig.load(project, Map.of());
        var output = new StringWriter();
        try (var input = new Scanner(commands)) {
            Main.run(config, input, new PrintWriter(output, true),
                    provider -> LlmClientFactory.create(provider, config), project, data);
        }
        return output.toString();
    }
}
