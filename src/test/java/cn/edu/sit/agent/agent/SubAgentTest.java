package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.plan.Task;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.ToolRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SubAgentTest {
    @TempDir Path project;

    @Test
    void restrictedRolesHideAndDenyUnapprovedToolsAtExecution() throws Exception {
        var registry = ToolRegistry.forProject(project);
        var claims = new ArrayList<List<String>>();
        var calls = new AtomicInteger();
        var client = client((messages, specs) -> {
            claims.add(specs.stream().map(ToolSpec::name).toList());
            if (calls.incrementAndGet() % 2 == 1)
                return call("write_file", "{\"path\":\"out.txt\",\"content\":\"unexpected\"}");
            assertTrue(messages.get(messages.size() - 1).content().contains("PERMISSION"));
            return answer("{\"status\":\"completed\",\"result\":\"claimed\"}");
        });
        for (var role : List.of(AgentRole.WORKER, AgentRole.REVIEWER)) {
            var scoped = new SubAgent(role, client, registry, null, "role", Task.TaskType.FILE_READ,
                    Set.of("read_file", "write_file"), false, new AgentBudget.Limits(0, 4));
            assertTrue(scoped.run("inspect", "goal", new CancellationToken()).permissionDenied());
        }
        assertTrue(claims.stream().allMatch(names -> names.equals(List.of("read_file"))));
        assertFalse(Files.exists(project.resolve("out.txt")));
        assertTrue(registry.find("write_file").isPresent());
    }

    @Test
    void freshActivationsStartWithSeparateHistoryAndBudget() throws Exception {
        Files.writeString(project.resolve("a.txt"), "content");
        var client = client((messages, specs) -> {
            if (!specs.isEmpty()) {
                assertEquals(2, messages.size());
                return call("read_file", "{\"path\":\"a.txt\"}");
            }
            return answer("summary");
        });
        var registry = ToolRegistry.forProject(project);
        for (int attempt = 0; attempt < 2; attempt++) {
            var scoped = new SubAgent(AgentRole.WORKER, client, registry, null, "worker" + attempt,
                    Task.TaskType.FILE_READ, Set.of("read_file"), false, new AgentBudget.Limits(0, 1));
            var outcome = scoped.run("read", "goal", new CancellationToken());
            assertEquals(AgentResult.Status.PARTIAL, outcome.result().status());
            assertEquals(1, outcome.result().iterations());
            assertEquals(1, outcome.evidence().size());
        }
    }

    @Test
    void plannerRejectsToolCallsWithoutExecutingOrRetrying() {
        var registry = ToolRegistry.forProject(project);
        var invocations = new AtomicInteger();
        var client = client((messages, tools) -> {
            assertTrue(tools.isEmpty());
            invocations.incrementAndGet();
            return call("write_file", "{\"path\":\"out.txt\",\"content\":\"unexpected\"}");
        });
        var planner = new SubAgent(AgentRole.PLANNER, client, registry, null, "planner", null,
                Set.of("write_file"), false, new AgentBudget.Limits(0, 1));
        assertThrows(IOException.class, () -> planner.plan("goal", new CancellationToken()));
        assertEquals(1, invocations.get());
        assertFalse(Files.exists(project.resolve("out.txt")));
    }

    static ChatResponse answer(String content) {
        return new ChatResponse(content, "", List.of(), "stop", null);
    }

    static ChatResponse call(String name, String arguments) {
        return new ChatResponse("", "", List.of(new ToolCall("tool-1", name, arguments)), "tool_calls", null);
    }

    static LlmClient client(Script script) {
        return new LlmClient() {
            @Override public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink)
                    throws IOException {
                return script.respond(messages, tools);
            }
            @Override public String getProviderName() { return "test"; }
            @Override public String getModelName() { return "test"; }
        };
    }

    @FunctionalInterface
    interface Script {
        ChatResponse respond(List<Message> messages, List<ToolSpec> tools) throws IOException;
    }
}
