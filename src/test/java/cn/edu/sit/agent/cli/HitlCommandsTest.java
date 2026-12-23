package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.agent.AgentRole;
import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.llm.ChatResponse;
import cn.edu.sit.agent.llm.LlmClient;
import cn.edu.sit.agent.llm.Message;
import cn.edu.sit.agent.llm.MockClient;
import cn.edu.sit.agent.llm.StreamSink;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.llm.ToolSpec;
import cn.edu.sit.agent.policy.AuditLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import static org.junit.jupiter.api.Assertions.*;

class HitlCommandsTest {
    @TempDir Path temporary;

    @Test
    void offlineReplRejectsHighRiskCallsAndDisplaysAudit() throws Exception {
        Path project = Files.createDirectory(temporary.resolve("project"));
        Path data = temporary.resolve("data");
        String output = run(project, data, "/policy\n演示审批\nn\n演示硬拒绝\n/audit 5\nexit\n");
        assertTrue(output.contains("当前策略 ask"), output);
        assertTrue(output.contains("[n] 拒绝"), output);
        assertTrue(output.contains("用户拒绝，未执行"), output);
        assertTrue(output.contains("deny (hitl)"), output);
        assertTrue(output.contains("deny (policy)"), output);
        assertEquals(1, output.lines().filter(line -> line.contains("[n] 拒绝")).count());
        var audit = new AuditLog(data).recent(5);
        assertEquals(List.of(AuditLog.Approver.policy, AuditLog.Approver.hitl),
                audit.stream().map(AuditLog.Entry::approver).toList());
    }

    @Test
    void planPolicyRoutesOrdinaryGoalThroughExistingPlanReview() throws Exception {
        Path project = Files.createDirectory(temporary.resolve("project"));
        Files.writeString(project.resolve("pom.xml"), "<project>fixture</project>");
        String output = run(project, temporary.resolve("data"), "/policy plan\n只读取 pom.xml\n\nexit\n");
        assertTrue(output.contains("当前策略 plan"), output);
        assertTrue(output.contains("计划已生成"), output);
        assertTrue(output.contains("<project>fixture</project>"), output);
    }

    @Test
    void teamWorkerCannotDeliverAWriteRejectedThroughTheRepl() throws Exception {
        Path project = Files.createDirectory(temporary.resolve("project"));
        Path data = temporary.resolve("data");
        var scripted = new LlmClient() {
            @Override
            public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) {
                String role = messages.get(0).content();
                if (AgentRole.PLANNER.matchesPrompt(role)) {
                    return reply("""
                            {"summary":"写入测试","steps":[{"id":"write","role":"WORKER",
                            "description":"写入示例文件","type":"FILE_WRITE","dependencies":[]}]}
                            """);
                }
                assertTrue(AgentRole.WORKER.matchesPrompt(role));
                if ("tool".equals(messages.get(messages.size() - 1).role())) {
                    return reply("{\"status\":\"completed\",\"result\":\"文件已写入\"}");
                }
                return new ChatResponse("", "", List.of(new ToolCall("write", "write_file",
                        "{\"path\":\"fixture.txt\",\"content\":\"test\"}")), "tool_calls", null);
            }

            @Override public String getProviderName() { return "test"; }
            @Override public String getModelName() { return "test"; }
        };
        String output = run(project, data, "/team 写入示例文件\nn\n/audit\nexit\n", scripted);
        assertTrue(output.contains("请求执行 write_file"), output);
        assertTrue(output.contains("团队任务未完成"), output);
        assertTrue(output.contains("deny (hitl)"), output);
        assertFalse(Files.exists(project.resolve("fixture.txt")));
    }

    private static ChatResponse reply(String text) {
        return new ChatResponse(text, "", List.of(), "stop", null);
    }

    private static String run(Path project, Path data, String commands) {
        return run(project, data, commands, new MockClient(0));
    }

    private static String run(Path project, Path data, String commands, LlmClient client) {
        var config = AgentConfig.load(project, Map.of());
        var out = new StringWriter();
        try (var input = new Scanner(commands)) {
            Main.run(config, input, new PrintWriter(out, true), provider -> client, project, data);
        }
        return out.toString();
    }
}
