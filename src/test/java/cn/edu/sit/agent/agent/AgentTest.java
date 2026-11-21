package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.EchoTool;
import cn.edu.sit.agent.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AgentTest {
    @Test
    void executesCallsSequentiallyAndReturnsResultsWithMatchingIdsAndReasoning() {
        FakeClient llm = new FakeClient(List.of(call("one", "echo", "{\"text\":\"first\"}"),
                answer("final")));
        Agent agent = new Agent(llm, registry());

        AgentResult result = agent.run("task");

        assertEquals(AgentResult.Status.COMPLETED, result.status());
        assertEquals("final", result.content());
        assertEquals(2, result.iterations());
        List<Message> secondRequest = llm.messages.get(1);
        Message assistant = secondRequest.get(2);
        assertEquals("assistant", assistant.role());
        assertEquals("reason", assistant.reasoningContent());
        assertEquals("one", assistant.toolCalls().get(0).id());
        assertEquals("tool", secondRequest.get(3).role());
        assertEquals("one", secondRequest.get(3).toolCallId());
        assertTrue(secondRequest.get(3).content().contains("first"));
        assertTrue(secondRequest.get(3).content().contains("untrusted-data"));
    }

    @Test
    void noToolResponseFinishesImmediatelyAndHistoryPersistsAcrossInputs() {
        FakeClient llm = new FakeClient(List.of(answer("first"), answer("second")));
        Agent agent = new Agent(llm, registry());

        assertEquals(1, agent.run("input-one").iterations());
        assertEquals(1, agent.run("input-two").iterations());
        assertEquals(List.of("system", "user", "assistant", "user"),
                llm.messages.get(1).stream().map(Message::role).toList());
        assertEquals("input-one", llm.messages.get(1).get(1).content());
        assertEquals(5, agent.history().size());
        assertThrows(UnsupportedOperationException.class, () -> agent.history().clear());
    }

    @Test
    void multipleCallsKeepOrderAndModelCanRecoverFromUnknownToolAndBadArguments() {
        ChatResponse batch = new ChatResponse("", "", List.of(
                new ToolCall("a", "unknown", "{}"), new ToolCall("b", "echo", "[]"),
                new ToolCall("c", "echo", "{\"text\":\"ok\"}")), "tool_calls", null);
        FakeClient llm = new FakeClient(List.of(batch, answer("recovered")));

        assertEquals("recovered", new Agent(llm, registry()).run("task").content());
        List<Message> results = llm.messages.get(1).stream().filter(m -> "tool".equals(m.role())).toList();
        assertEquals(List.of("a", "b", "c"), results.stream().map(Message::toolCallId).toList());
        assertTrue(results.get(0).content().contains("UNKNOWN_TOOL"));
        assertTrue(results.get(1).content().contains("INVALID_ARGUMENT"));
        assertTrue(results.get(2).content().contains("ok"));
    }

    @Test
    void thirdStepRemindsOnceAndFifthStepFinalizesOnceWithoutTools() {
        List<ChatResponse> responses = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            responses.add(call("id-" + i, "echo", "{\"text\":\"repeat\"}"));
        }
        responses.add(answer("已完成：保留结果；已验证：工具执行；未完成：任务；下一步：改变策略。"));
        FakeClient llm = new FakeClient(responses);
        Agent agent = new Agent(llm, registry());
        List<String> notices = new ArrayList<>();

        AgentResult result = agent.run("task", new CancellationToken(), new AgentListener() {
            @Override
            public void onNotice(String text) { notices.add(text); }
        });

        assertEquals(AgentResult.Status.PARTIAL, result.status());
        assertEquals(5, result.iterations());
        assertEquals(6, llm.messages.size());
        assertTrue(llm.tools.get(5).isEmpty());
        assertEquals(1, notices.stream().filter(n -> n.startsWith("[runaway guard]")).count());
        assertFalse(llm.messages.get(2).stream().anyMatch(m -> m.content() != null && m.content().contains("[runaway guard]")));
        assertTrue(llm.messages.get(3).stream().anyMatch(m -> m.content() != null && m.content().contains("[runaway guard]")));
        assertFalse(agent.history().stream().anyMatch(m -> "user".equals(m.role())
                && m.content().contains("[runaway guard]")));
        assertTrue(result.content().contains("部分完成"));
    }

    @Test
    void explicitIterationBudgetPermitsExactlyOneAdditionalFinalizationAndNeverExecutesItsCalls() {
        FakeClient llm = new FakeClient(List.of(call("normal", "echo", "{\"text\":\"normal\"}"),
                call("forbidden", "echo", "{\"text\":\"must-not-run\"}")));
        Agent agent = new Agent(llm, registry(), new AgentBudget.Limits(0, 1));

        AgentResult result = agent.run("task");

        assertEquals(AgentResult.Status.PARTIAL, result.status());
        assertEquals(2, llm.messages.size());
        assertTrue(llm.tools.get(1).isEmpty());
        assertEquals(List.of("normal"), agent.history().stream().filter(m -> "tool".equals(m.role()))
                .map(Message::toolCallId).toList());
        assertTrue(agent.history().stream().filter(m -> "assistant".equals(m.role()))
                .noneMatch(m -> m.toolCalls().stream().anyMatch(c -> c.id().equals("forbidden"))));
    }

    @Test
    void unknownUsageTriggersFinalizationOnlyWhenTokenBudgetIsEnabled() {
        FakeClient llm = new FakeClient(List.of(call("a", "echo", "{\"text\":\"ok\"}"), answer("partial")));

        AgentResult result = new Agent(llm, registry(), new AgentBudget.Limits(1000, 0)).run("task");

        assertEquals(AgentResult.Status.PARTIAL, result.status());
        assertTrue(result.reason().contains("未知"));
        assertFalse(result.usageComplete());
        assertEquals(0, result.knownTokens());
        assertTrue(llm.tools.get(1).isEmpty());
    }

    @Test
    void knownTokenBudgetTriggersAfterRecordedUsage() {
        ChatResponse first = new ChatResponse("", "", List.of(new ToolCall("id", "echo", "{\"text\":\"ok\"}")),
                "tool_calls", new Usage(8, 2));
        FakeClient llm = new FakeClient(List.of(first, new ChatResponse("partial", "", List.of(), "stop", new Usage(1, 1))));

        AgentResult result = new Agent(llm, registry(), new AgentBudget.Limits(10, 0)).run("task");

        assertEquals(AgentResult.Status.PARTIAL, result.status());
        assertEquals(12, result.knownTokens());
        assertTrue(result.usageComplete());
    }

    @Test
    void finalizationFailureReturnsFourSectionPartialResultInsteadOfLosingFacts() {
        FakeClient llm = new FakeClient(List.of(call("id", "echo", "{\"text\":\"done\"}")));

        AgentResult result = new Agent(llm, registry(), new AgentBudget.Limits(0, 1)).run("task");

        assertEquals(AgentResult.Status.PARTIAL, result.status());
        for (String section : List.of("已完成", "已验证", "未完成", "下一步")) {
            assertTrue(result.content().contains(section));
        }
        assertFalse(result.content().contains("secret-failure"));
    }

    @Test
    void cancellationBeforeRunMakesNoRequestAndNoHistoryChange() {
        FakeClient llm = new FakeClient(List.of());
        Agent agent = new Agent(llm, registry());
        CancellationToken token = new CancellationToken();
        token.cancel();

        assertEquals(AgentResult.Status.CANCELLED, agent.run("task", token, AgentListener.NO_OP).status());
        assertEquals(1, agent.history().size());
        assertTrue(llm.messages.isEmpty());
        assertNull(CancellationContext.current());
    }

    @Test
    void cancellationBetweenToolsRetainsFirstResultAndSettlesRemainingIds() {
        ChatResponse batch = new ChatResponse("", "", List.of(new ToolCall("a", "echo", "{\"text\":\"one\"}"),
                new ToolCall("b", "echo", "{\"text\":\"two\"}")), "tool_calls", null);
        FakeClient llm = new FakeClient(List.of(batch));
        Agent agent = new Agent(llm, registry());
        CancellationToken token = new CancellationToken();
        AtomicInteger calls = new AtomicInteger();

        AgentResult result = agent.run("task", token, new AgentListener() {
            @Override
            public void onToolResult(cn.edu.sit.agent.tool.ToolExecutionResult result) {
                calls.incrementAndGet();
                token.cancel();
            }
        });

        assertEquals(AgentResult.Status.CANCELLED, result.status());
        assertEquals(1, calls.get());
        List<Message> history = agent.history().stream().filter(m -> "tool".equals(m.role())).toList();
        assertEquals(List.of("a", "b"), history.stream().map(Message::toolCallId).toList());
        assertTrue(history.get(1).content().contains("NOT_EXECUTED"));
        assertEquals(1, llm.messages.size());
        assertNull(CancellationContext.current());
    }

    @Test
    void duplicateIdsAndTruncatedArgumentsCannotExecuteTools() {
        ChatResponse duplicates = new ChatResponse("", "", List.of(new ToolCall("same", "echo", "{}"),
                new ToolCall("same", "echo", "{}")), "tool_calls", null);
        Agent duplicateAgent = new Agent(new FakeClient(List.of(duplicates)), registry());
        assertEquals(AgentResult.Status.FAILED, duplicateAgent.run("task").status());
        assertTrue(duplicateAgent.history().stream().noneMatch(m -> "tool".equals(m.role())));

        ChatResponse truncated = new ChatResponse("partial", "", List.of(new ToolCall("id", "echo", "{broken")), "length", null);
        Agent truncatedAgent = new Agent(new FakeClient(List.of(truncated)), registry());
        assertEquals(AgentResult.Status.PARTIAL, truncatedAgent.run("task").status());
        assertTrue(truncatedAgent.history().get(3).content().contains("NOT_EXECUTED"));
    }

    @Test
    void repeatStateAndTemporaryRemindersAreResetForEachUserTask() {
        List<ChatResponse> responses = new ArrayList<>();
        for (int turn = 0; turn < 2; turn++) {
            for (int i = 0; i < 3; i++) {
                responses.add(call("id-" + turn + "-" + i, "echo", "{\"text\":\"same\"}"));
            }
            responses.add(answer("done"));
        }
        FakeClient llm = new FakeClient(responses);
        Agent agent = new Agent(llm, registry());
        List<String> reminders = new ArrayList<>();
        AgentListener listener = new AgentListener() {
            @Override public void onNotice(String text) { reminders.add(text); }
        };

        assertEquals(AgentResult.Status.COMPLETED, agent.run("one", new CancellationToken(), listener).status());
        assertEquals(AgentResult.Status.COMPLETED, agent.run("two", new CancellationToken(), listener).status());

        assertEquals(2, reminders.size());
        assertFalse(llm.messages.get(4).stream().anyMatch(m -> "user".equals(m.role())
                && m.content().contains("[runaway guard]")));
        assertEquals(8, llm.messages.size());
    }

    @Test
    void interruptedActiveToolIsMarkedUnknownAndNextTaskCanContinueWithValidHistory() {
        ToolRegistry registry = registry();
        registry.register(new cn.edu.sit.agent.tool.Tool() {
            @Override public String name() { return "cancel_tool"; }
            @Override public String description() { return "test"; }
            @Override public com.fasterxml.jackson.databind.JsonNode parameters() {
                return cn.edu.sit.agent.util.Json.parseUnchecked("{\"type\":\"object\"}");
            }
            @Override public String execute(java.util.Map<String, Object> args) throws Exception {
                CancellationContext.current().cancel();
                throw new java.io.InterruptedIOException();
            }
        });
        ChatResponse batch = new ChatResponse("", "", List.of(new ToolCall("active", "cancel_tool", "{}"),
                new ToolCall("pending", "echo", "{\"text\":\"not-run\"}")), "tool_calls", null);
        FakeClient llm = new FakeClient(List.of(batch, answer("next-task")));
        Agent agent = new Agent(llm, registry);

        assertEquals(AgentResult.Status.CANCELLED, agent.run("one").status());
        List<Message> tools = agent.history().stream().filter(m -> "tool".equals(m.role())).toList();
        assertTrue(tools.get(0).content().contains("CANCELLED"));
        assertTrue(tools.get(1).content().contains("NOT_EXECUTED"));
        assertEquals(AgentResult.Status.COMPLETED, agent.run("two").status());
        assertNull(CancellationContext.current());
    }

    private static ToolRegistry registry() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new EchoTool());
        return registry;
    }

    private static ChatResponse call(String id, String name, String arguments) {
        return new ChatResponse("", "reason", List.of(new ToolCall(id, name, arguments)), "tool_calls", null);
    }

    private static ChatResponse answer(String content) {
        return new ChatResponse(content, "", List.of(), "stop", null);
    }

    private static final class FakeClient implements LlmClient {
        private final List<ChatResponse> responses;
        private final List<List<Message>> messages = new ArrayList<>();
        private final List<List<ToolSpec>> tools = new ArrayList<>();

        private FakeClient(List<ChatResponse> responses) { this.responses = responses; }

        @Override
        public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException {
            this.messages.add(List.copyOf(messages));
            this.tools.add(List.copyOf(tools));
            int index = this.messages.size() - 1;
            if (index >= responses.size()) {
                throw new IOException("secret-failure");
            }
            return responses.get(index);
        }

        @Override
        public String getProviderName() { return "fake"; }

        @Override
        public String getModelName() { return "fake-model"; }
    }
}
