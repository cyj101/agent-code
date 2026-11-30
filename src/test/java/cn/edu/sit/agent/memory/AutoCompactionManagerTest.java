package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.tool.ToolExecutionResult;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static cn.edu.sit.agent.memory.MemoryTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class AutoCompactionManagerTest {
    @Test void clearsBeforeSummarizingAndPreservesPairingRecentThreeAndShortResults() throws Exception {
        ConversationHistory history = history(); history.add(Message.user("goal"), ConversationHistory.Origin.USER);
        for (int i = 0; i < 7; i++) transaction(history, "id" + i, i == 1 ? "short" : "x".repeat(5000), ToolExecutionResult.Error.NONE);
        AtomicInteger calls = new AtomicInteger();
        var manager = new AutoCompactionManager(client((m,t) -> { calls.incrementAndGet(); return answer(summary()); }));
        var result = manager.compact(history, new TokenBudget(12000, 1000, 1000), List.of(), false, 0);
        assertEquals(3, result.cleared()); assertFalse(result.summarized()); assertEquals(0, calls.get());
        ConversationHistory.validate(history.items());
        var tools = history.messages().stream().filter(m -> m.role().equals("tool")).toList();
        assertTrue(tools.get(0).content().contains("已清理")); assertTrue(tools.get(1).content().contains("short"));
        assertTrue(tools.get(0).content().contains("\"successful\":true"));
        assertTrue(tools.get(0).content().contains("\"error\":\"NONE\""));
        assertTrue(tools.get(6).content().length() > 5000);
    }
    @Test void doesNotClearFailedResultsAndKeepsOffloadReference() {
        ConversationHistory history = history(); history.add(Message.user("goal"), ConversationHistory.Origin.USER);
        transaction(history, "failure", "bad".repeat(500), ToolExecutionResult.Error.TIMEOUT);
        transaction(history, "offload", "文件: .agent/tool-outputs/session/out.txt\n" + "x".repeat(800), ToolExecutionResult.Error.NONE);
        for (int i = 0; i < 3; i++) transaction(history, "recent" + i, "x".repeat(800), ToolExecutionResult.Error.NONE);
        assertEquals(1, new ToolResultClearer().clear(history));
        assertTrue(history.messages().get(3).content().contains("TIMEOUT"));
        assertTrue(history.messages().get(5).content().contains(".agent/tool-outputs/session/out.txt"));
    }
    @Test void summarizesOnlyWhenStillAboveThresholdAndReportsFailureWithoutDiscarding() throws Exception {
        ConversationHistory history = history();
        for (int i = 0; i < 7; i++) {
            history.add(Message.user("goal " + "x".repeat(4000)), ConversationHistory.Origin.USER);
            history.add(Message.assistant("answer " + "x".repeat(4000)), ConversationHistory.Origin.ASSISTANT);
        }
        var result = new AutoCompactionManager(client((m,t) -> answer(summary()))).compact(history, new TokenBudget(10000, 500, 500), List.of(), false, 0);
        assertTrue(result.summarized()); assertTrue(result.after() < result.before());
        ConversationHistory large = history(); large.add(Message.user("x".repeat(50000)), ConversationHistory.Origin.USER);
        var before = large.items();
        var failed = new AutoCompactionManager(client((m,t) -> { fail("single giant user input is indivisible"); return null; }))
                .compact(large, new TokenBudget(10000, 500, 500), List.of(), false, 0);
        assertFalse(failed.summarized()); assertEquals(before, large.items());
    }
}
