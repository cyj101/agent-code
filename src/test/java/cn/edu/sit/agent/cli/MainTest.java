package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.llm.ChatResponse;
import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.llm.LlmClientFactory;
import cn.edu.sit.agent.llm.Message;
import cn.edu.sit.agent.llm.StreamSink;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.llm.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.Scanner;

import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    @Test
    void planDemoRunsActualFileToolsAndShowsSummaryOnce() throws Exception {
        java.nio.file.Files.writeString(directory.resolve("pom.xml"), "<project>phase04-fixture</project>");
        java.nio.file.Files.createDirectories(directory.resolve("src/main"));
        java.nio.file.Files.createDirectories(directory.resolve("src/test"));
        java.nio.file.Files.writeString(directory.resolve("src/main/real-main.txt"), "main");
        java.nio.file.Files.writeString(directory.resolve("src/test/real-test.txt"), "test");
        String text = runPlan("/plan 读取 pom.xml、列出 src 结构，最后汇总\n\nexit\n");
        assertTrue(text.contains("4 个任务，2 批"), text);
        assertTrue(text.contains("本轮并行执行 3 个任务"), text);
        assertTrue(text.contains("phase04-fixture"), text);
        assertTrue(text.contains("real-main.txt"), text);
        assertTrue(text.contains("real-test.txt"), text);
        assertTrue(text.contains("✅ 全部完成"), text);
        assertEquals(1, text.split("汇总（依据直接依赖的实际工具结果）", -1).length - 1);
    }
    @Test
    void planReviewCancelAndEofExecuteNoTools() {
        for (String command : List.of("/plan 只读取 pom.xml\ncancel\nexit\n", "/plan 只读取 pom.xml\n")) {
            String text = runPlan(command);
            assertTrue(text.contains("已取消本次计划执行"), text);
            assertFalse(text.contains("调用 read_file"), text);
            assertFalse(text.contains("重新规划"), text);
        }
    }
    @Test
    void planSupplementRevisesThenRequiresAnotherConfirmation() {
        String text = runPlan("/plan 读取 pom.xml、列出 src 结构，最后汇总\n只读取 pom.xml\ncancel\nexit\n");
        assertTrue(text.contains("4 个任务，2 批"), text);
        assertTrue(text.contains("2 个任务，2 批"), text);
        assertEquals(2, text.split("回车执行 / 输入补充要求 / cancel", -1).length - 1);
        assertFalse(text.contains("调用 read_file"), text);
    }
    @Test
    void emptyPlanArgumentAndUnsupportedMockGoalFailLocally() {
        String text = runPlan("/plan\n/plan unsupported\nexit\n");
        assertTrue(text.contains("用法：/plan <任务>"), text);
        assertTrue(text.contains("规划 mock 仅支持演示目标"), text);
        assertFalse(text.contains("开始执行"), text);
    }
    private String runPlan(String commands) {
        AgentConfig config = AgentConfig.load(directory, Map.of());
        StringWriter output = new StringWriter();
        try (Scanner input = new Scanner(commands)) {
            Main.run(config, input, new PrintWriter(output, true), provider -> LlmClientFactory.create(provider, config), directory);
        }
        return output.toString();
    }
    @TempDir
    Path directory;

    @Test
    void showsBannerHelpAndVersionWithoutKey() {
        String output = run("help\nversion\nexit\n", Map.of());

        assertTrue(output.startsWith("agent-backend v1.0-SNAPSHOT · Java "));
        assertTrue(output.contains("provider=mock · key=未配置"));
        assertTrue(output.contains("help      显示帮助"));
        assertTrue(output.contains("version   显示版本"));
        assertTrue(output.contains("exit      退出"));
        assertTrue(output.contains("agent-backend> agent-backend v1.0-SNAPSHOT"));
    }

    @Test
    void hidesConfiguredKeyInBanner() {
        String secret = "sample-private-key-98765";

        String output = run("exit\n", Map.of("DEEPSEEK_API_KEY", secret));

        assertTrue(output.contains("key=****"));
        assertFalse(output.contains(secret));
        assertFalse(output.contains("98765"));
    }

    @Test
    void handlesBlankWhitespaceUnknownCommandsAndEof() {
        String output = run("\n   \n/unknown\n  help  \n", Map.of());

        assertEquals(1, output.split("未知命令", -1).length - 1);
        assertTrue(output.contains("显示帮助"));
        assertTrue(output.endsWith("agent-backend> " + System.lineSeparator()));
    }

    @Test
    void exitsImmediatelyWithoutProcessingRemainingInput() {
        String output = run("exit\nunknown\nhelp\n", Map.of());

        assertFalse(output.contains("未知命令"));
        assertFalse(output.contains("显示帮助"));
        assertEquals(1, output.split("agent-backend> ", -1).length - 1);
    }

    @Test
    void emptyInputExitsCleanly() {
        assertTrue(run("", Map.of()).endsWith("agent-backend> " + System.lineSeparator()));
    }

    @Test
    void streamsPlainTextAndShowsCurrentOfflineModel() {
        String output = run("/model mock\n你好😀\n/model\nexit\n", Map.of());

        assertTrue(output.contains("已切换到 mock"));
        assertTrue(output.contains("模型输出：你好😀"));
        assertTrue(output.contains("当前 provider=mock, model=mock-default"));
    }

    @Test
    void failedSwitchPreservesCurrentModelAndUnknownSlashCommandStaysLocal() {
        String output = run("/model deepseek\n/model\n/unknown\n/model mock extra\nexit\n", Map.of());

        assertTrue(output.contains("未配置 API Key"));
        assertTrue(output.contains("当前 provider=mock, model=mock-default"));
        assertTrue(output.contains("未知命令"));
        assertTrue(output.contains("用法：/model"));
    }

    @Test
    void failedRequestKeepsProviderAndDoesNotPrintRawErrorOrSilentlyEcho() {
        AgentConfig config = AgentConfig.load(directory, Map.of("LLM_API_KEY", "sample-key"));
        StringWriter output = new StringWriter();
        LlmClient broken = stub(null, new IOException("secret-response-body"));
        try (Scanner input = new Scanner("question\n/model\nexit\n")) {
            Main.run(config, input, new PrintWriter(output, true),
                    provider -> "deepseek".equals(provider) ? broken : LlmClientFactory.create(provider, config));
        }

        assertTrue(output.toString().contains("请求失败"));
        assertTrue(output.toString().contains("当前 provider=deepseek, model=test-model"));
        assertFalse(output.toString().contains("secret-response-body"));
        assertFalse(output.toString().contains("question"));
    }

    @Test
    void reportsTruncationAndDoesNotExecuteIncompleteToolCalls() {
        ChatResponse response = new ChatResponse("partial", "",
                List.of(new ToolCall("call-id", "not_executed", "{}")), "length", null);
        StringWriter output = new StringWriter();
        try (Scanner input = new Scanner("question\nexit\n")) {
            Main.run(AgentConfig.load(directory, Map.of()), input,
                    new PrintWriter(output, true), provider -> stub(response, null));
        }

        assertTrue(output.toString().contains("partial"));
        assertFalse(output.toString().contains("调用 not_executed"));
        assertTrue(output.toString().contains("回答因长度限制被截断"));
    }

    @Test
    void mockDirectoryDemoUsesActualFixtureAndPrintsOneFinalAnswer() throws Exception {
        java.nio.file.Files.writeString(directory.resolve("fixture.txt"), "content");
        StringWriter output = new StringWriter();
        AgentConfig config = AgentConfig.load(directory, Map.of());
        try (Scanner input = new Scanner("/model mock\n列出当前目录\nexit\n")) {
            Main.run(config, input, new PrintWriter(output, true),
                    provider -> LlmClientFactory.create(provider, config), directory);
        }
        assertTrue(output.toString().contains("调用 list_dir {\"path\":\".\"}"));
        assertTrue(output.toString().contains("工具结果：[\"fixture.txt\"]"));
        assertEquals(1, output.toString().split("当前目录条目", -1).length - 1);
        assertTrue(output.toString().contains("第 2 轮"));
    }

    @Test
    void mockFileDemoActuallyEditsCompilesAndRunsInTemporaryProject() throws Exception {
        java.nio.file.Files.createDirectory(directory.resolve("demo"));
        java.nio.file.Files.copy(Path.of("demo/Hello.java"), directory.resolve("demo/Hello.java"));
        AgentConfig config = AgentConfig.load(directory, Map.of());
        StringWriter output = new StringWriter();
        try (Scanner input = new Scanner("/model mock\n把 demo/Hello.java 的 Hello World 改成 Hello Agent，然后编译运行\ny\ny\nexit\n")) {
            Main.run(config, input, new PrintWriter(output, true), provider -> LlmClientFactory.create(provider, config), directory);
        }
        String text = output.toString();
        assertTrue(text.contains("调用 read_file"), text);
        assertTrue(text.contains("调用 edit_file"), text);
        assertTrue(text.contains("-Hello World\n+Hello Agent"), text);
        assertTrue(text.contains("调用 execute_command"), text);
        assertTrue(text.contains("exit code: 0"), text);
        assertTrue(text.contains("实际编译运行输出 Hello Agent"), text);
        assertTrue(java.nio.file.Files.readString(directory.resolve("demo/Hello.java")).contains("Hello Agent"));
        assertTrue(java.nio.file.Files.exists(directory.resolve("demo/Hello.class")));
        assertTrue(java.nio.file.Files.readString(Path.of("demo/Hello.java")).contains("Hello World"));
    }

    private LlmClient stub(ChatResponse response, IOException failure) {
        return new LlmClient() {
            @Override
            public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                sink.onContentDelta(response.content());
                return response;
            }

            @Override
            public String getProviderName() { return "deepseek"; }

            @Override
            public String getModelName() { return "test-model"; }
        };
    }

    private String run(String commands, Map<String, String> environment) {
        StringWriter output = new StringWriter();
        try (Scanner input = new Scanner(commands)) {
            Main.run(AgentConfig.load(directory, environment), input, new PrintWriter(output, true));
        }
        return output.toString();
    }
}
