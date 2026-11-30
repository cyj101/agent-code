package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.agent.*;
import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static cn.edu.sit.agent.memory.MemoryTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class MemoryManagerTest {
    @TempDir Path directory;
    private MemoryManager persistent(LlmClient client) throws IOException { return MemoryManager.persistent(client, directory.resolve("data"), directory); }
    @Test void clearAndNewSessionKeepExplicitMemoryButDoNotDuplicateSystemInjection() throws Exception {
        var client = client((m,t) -> answer("ok")); var memory = persistent(client); memory.initialize("base");
        memory.save("JDK 是 17", "project"); memory.beginQuery("JDK"); memory.add(Message.user("JDK"), ConversationHistory.Origin.USER);
        String first = memory.prepare(List.of()).get(0).content(); assertTrue(first.contains("JDK 是 17"));
        memory.beginQuery("JDK"); assertEquals(first, memory.prepare(List.of()).get(0).content());
        assertEquals("base", memory.messages().get(0).content());
        memory.clear(); assertEquals(1, memory.messages().size());
        var next = persistent(client); next.initialize("new-base"); next.beginQuery("JDK");
        assertTrue(next.prepare(List.of()).get(0).content().contains("JDK 是 17"));
    }
    @Test void automaticCandidatesAreOffByDefaultThenRemainExcludedUntilExplicitConfirmation() throws Exception {
        String old = System.getProperty("agent.memory.auto.extract");
        try {
            System.clearProperty("agent.memory.auto.extract"); AtomicInteger calls = new AtomicInteger();
            var memory = persistent(client((m,t) -> { calls.incrementAndGet(); return answer("{\"facts\":[{\"quote\":\"本项目使用 JDK 17\"}]}"); }));
            memory.initialize("base"); assertEquals(0, memory.extractCandidates("本项目使用 JDK 17。")); assertEquals(0, calls.get());
            System.setProperty("agent.memory.auto.extract", "true"); assertEquals(1, memory.extractCandidates("本项目使用 JDK 17。"));
            memory.beginQuery("JDK"); assertFalse(memory.prepare(List.of()).get(0).content().contains("Project Context"));
            var candidate = memory.memories().get(0); assertTrue(candidate.candidate());
            memory.confirm(candidate.id()); memory.beginQuery("JDK"); assertTrue(memory.prepare(List.of()).get(0).content().contains("本项目使用 JDK 17"));
        } finally { if (old == null) System.clearProperty("agent.memory.auto.extract"); else System.setProperty("agent.memory.auto.extract", old); }
    }
    @Test void overlargeIndivisibleInputStopsBeforeModelRequest() {
        AtomicInteger calls = new AtomicInteger(); var client = client((m,t) -> { calls.incrementAndGet(); return answer("ok"); });
        var memory = new MemoryManager(client, new TokenBudget(4000, 500, 500), null, null, "", "main");
        var result = new Agent(client, new ToolRegistry(), memory).run("x".repeat(30000));
        assertEquals(AgentResult.Status.FAILED, result.status()); assertTrue(result.content().contains("上下文不足")); assertEquals(0, calls.get());
    }
    @Test void forkSharesDurableStorageButNotMessageListsAndRestoreRegeneratesSystem() throws Exception {
        var client = client((m,t) -> answer("ok")); var main = persistent(client); main.initialize("old-system");
        main.add(Message.user("main request"), ConversationHistory.Origin.USER); main.endRun();
        var task = main.fork(client, "task"); task.initialize("task-system"); task.add(Message.user("private task"), ConversationHistory.Origin.USER); task.endRun();
        assertEquals(2, main.messages().size()); main.save("JDK 是 17", "project"); assertEquals(1, task.memories().size());
        var restored = persistent(client); restored.initialize("current-system"); restored.resume(main.sessionId());
        assertEquals("current-system", restored.messages().get(0).content());
        assertEquals(2, restored.messages().size()); assertFalse(restored.messages().toString().contains("private task"));
    }
    @Test void failedDurableWritesNeverReturnSavedAndCorruptionDoesNotStopPlainChat() throws Exception {
        var client = client((m,t) -> answer("normal answer")); var memory = persistent(client);
        Files.writeString(directory.resolve("data/memory/long_term_memory.json"), "broken");
        assertThrows(IOException.class, () -> memory.save("JDK 是 17", "project"));
        List<String> notices = new ArrayList<>();
        var result = new Agent(client, new ToolRegistry(), memory).run("hello", new cn.edu.sit.agent.runtime.CancellationToken(), new AgentListener() {
            @Override public void onNotice(String notice) { notices.add(notice); }
        });
        assertEquals(AgentResult.Status.COMPLETED, result.status()); assertEquals("normal answer", result.content());
        assertTrue(notices.stream().anyMatch(n -> n.contains("长期记忆不可用")));
    }
    @Test void storageGuardRejectsEscapes() throws Exception {
        StoragePaths paths = new StoragePaths(directory);
        assertThrows(cn.edu.sit.agent.policy.PolicyException.class, () -> paths.resolve("../outside"));
        assertThrows(cn.edu.sit.agent.policy.PolicyException.class, () -> paths.resolve(directory.getParent().toString()));
    }
    @Test void summaryUsageParticipatesInTheCurrentRunBudget() throws Exception {
        AtomicInteger summaryRequests = new AtomicInteger(), finalRequests = new AtomicInteger();
        var client = client((messages, tools) -> {
            if (messages.get(0).content().startsWith("你是对话摘要助手。")) {
                summaryRequests.incrementAndGet(); return new ChatResponse(summary(), "", List.of(), "stop", new Usage(20, 5));
            }
            finalRequests.incrementAndGet(); assertTrue(tools.isEmpty());
            assertTrue(messages.get(messages.size() - 1).content().contains("不要再调用任何工具"));
            return new ChatResponse("partial", "", List.of(), "stop", new Usage(5, 2));
        });
        var memory = new MemoryManager(client, new TokenBudget(10000, 500, 500), null, null, "", "main");
        var agent = new Agent(client, new ToolRegistry(), new AgentBudget.Limits(10, 0), memory);
        for (int i = 0; i < 10; i++) {
            memory.add(Message.user("old user " + "x".repeat(4000)), ConversationHistory.Origin.USER);
            memory.add(Message.assistant("old response " + "x".repeat(4000)), ConversationHistory.Origin.ASSISTANT);
        }
        var result = agent.run("current goal");
        assertEquals(AgentResult.Status.PARTIAL, result.status()); assertTrue(result.reason().contains("Token 预算"));
        assertTrue(result.knownTokens() >= 32); assertTrue(summaryRequests.get() > 0); assertEquals(1, finalRequests.get());
    }
    @Test void planTasksRetrieveSharedFactsInIndependentSessionsWithoutLeakingIntoMainHistory() throws Exception {
        AtomicInteger taskRequests = new AtomicInteger();
        var client = client((messages, tools) -> {
            if (messages.get(0).content().startsWith("你是任务规划器。")) return answer("""
                    {"summary":"JDK analysis","tasks":[
                    {"id":"a","description":"JDK analysis A","type":"ANALYSIS","dependencies":[]},
                    {"id":"b","description":"JDK analysis B","type":"ANALYSIS","dependencies":[]}]}
                    """);
            taskRequests.incrementAndGet(); assertEquals(2, messages.size());
            assertTrue(messages.get(0).content().contains("JDK 是 17"));
            assertTrue(messages.get(1).content().contains("当前任务")); return answer("JDK evidence used");
        });
        var memory = persistent(client); memory.initialize("main-system"); memory.save("JDK 是 17", "project");
        var result = new PlanExecuteAgent(client, new ToolRegistry(), p -> PlanExecuteAgent.Decision.execute(), 2, memory)
                .run("分析 JDK 配置", new cn.edu.sit.agent.runtime.CancellationToken(), PlanExecuteAgent.Listener.NO_OP);
        assertEquals(AgentResult.Status.COMPLETED, result.status()); assertEquals(2, taskRequests.get());
        assertEquals(1, memory.messages().size());
        var restored = persistent(client); restored.initialize("fresh"); restored.resume(memory.sessionId());
        assertEquals(1, restored.messages().size(), "task and planner messages must not enter the main delivery view");
    }
}
