package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.tool.ToolExecutionResult;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static cn.edu.sit.agent.memory.MemoryTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class ConversationHistoryCompactorTest {
    private ConversationHistory rounds(int count) {
        ConversationHistory history = history();
        for (int i = 0; i < count; i++) {
            history.add(Message.user("goal-" + i + " details " + "x".repeat(1600)), ConversationHistory.Origin.USER);
            history.add(Message.assistant("answer-" + i + "x".repeat(1600)), ConversationHistory.Origin.ASSISTANT);
        }
        return history;
    }
    @Test void retainsRecentThreeRealUsersAndBaseSystem() throws Exception {
        ConversationHistory history = rounds(7);
        assertTrue(new ConversationHistoryCompactor(client((m,t) -> { assertTrue(t.isEmpty()); return answer(summary()); })).compact(history, 3, 12000));
        assertEquals("base", history.messages().get(0).content());
        var users = history.items().stream().filter(i -> i.origin() == ConversationHistory.Origin.USER).toList();
        assertEquals(3, users.size()); assertTrue(users.get(0).message().content().startsWith("goal-4"));
        assertTrue(history.items().stream().anyMatch(i -> i.origin() == ConversationHistory.Origin.SUMMARY));
    }
    @Test void sourceMetadataDistinguishesFakePrefixesFromInternalReminders() throws Exception {
        ConversationHistory history = rounds(4);
        history.add(Message.user("[runaway guard] INTERNAL_SECRET"), ConversationHistory.Origin.INTERNAL);
        history.add(Message.user("[PAICLI_SKILL_INJECTION] human input"), ConversationHistory.Origin.USER);
        assertTrue(new ConversationHistoryCompactor(client((m,t) -> {
            assertFalse(m.get(1).content().contains("INTERNAL_SECRET")); return answer(summary());
        })).compact(history, 1, 12000));
        assertTrue(history.messages().get(history.messages().size() - 1).content().contains("human input"));
    }
    @Test void invalidHeadingsIncompleteAndToolCallingSummariesLeaveHistoryUnchanged() throws Exception {
        for (ChatResponse response : List.of(answer("## 当前目标与成功条件\nmissing"),
                new ChatResponse(summary(), "", List.of(), "length", null),
                new ChatResponse(summary(), "", List.of(new ToolCall("x", "read_file", "{}")), "tool_calls", null))) {
            ConversationHistory history = rounds(5); var before = history.items();
            assertFalse(new ConversationHistoryCompactor(client((m,t) -> response)).compact(history, 3, 12000));
            assertEquals(before, history.items());
        }
    }
    @Test void failedSummaryRequestDoesNotMutateHistory() {
        ConversationHistory history = rounds(5); var before = history.items();
        assertThrows(IOException.class, () -> new ConversationHistoryCompactor(client((m,t) -> { throw new IOException("offline"); })).compact(history, 3, 12000));
        assertEquals(before, history.items());
    }
    @Test void singleLongReactTurnCompactsCompleteTransactionsAndPinsEvidence() throws Exception {
        ConversationHistory history = history(); history.add(Message.user("keep exact original goal"), ConversationHistory.Origin.USER);
        for (int i = 0; i < 9; i++) transaction(history, "call" + i, "actual-result-" + i + "x".repeat(1600), i == 0 ? ToolExecutionResult.Error.NON_ZERO_EXIT : ToolExecutionResult.Error.NONE);
        assertTrue(new ConversationHistoryCompactor(client((m,t) -> answer(summary()))).compact(history, 3, 12000));
        ConversationHistory.validate(history.items());
        assertEquals(1, history.items().stream().filter(i -> i.origin() == ConversationHistory.Origin.USER).count());
        assertEquals(List.of("call6", "call7", "call8"), history.messages().stream().filter(m -> m.role().equals("tool")).map(Message::toolCallId).toList());
        assertTrue(history.messages().stream().anyMatch(m -> m.content().contains("NON_ZERO_EXIT")));
        assertTrue(history.items().stream().anyMatch(i -> i.origin() == ConversationHistory.Origin.EVIDENCE));
    }
    @Test void largeHistoryUsesBoundedSummaryRequests() throws Exception {
        AtomicInteger requests = new AtomicInteger(); ConversationHistory history = rounds(25);
        assertTrue(new ConversationHistoryCompactor(client((m,t) -> {
            requests.incrementAndGet(); assertTrue(TokenBudget.estimate(m, t) <= 3000); return answer(summary());
        })).compact(history, 3, 3000));
        assertTrue(requests.get() > 1);
    }
    @Test void validatesAllFourHeadingsInOrderAndOnce() {
        assertTrue(ConversationHistoryCompactor.valid(summary()));
        assertFalse(ConversationHistoryCompactor.valid(summary() + "\n" + ConversationHistoryCompactor.HEADINGS.get(0)));
        List<String> reversed = new ArrayList<>(ConversationHistoryCompactor.HEADINGS); Collections.reverse(reversed);
        assertFalse(ConversationHistoryCompactor.valid(String.join("\n", reversed)));
    }
    @Test void doesNotCallSummaryWithoutAValidProtocolOrEnoughHistory() throws Exception {
        ConversationHistory history = history(); history.add(Message.user("goal"), ConversationHistory.Origin.USER);
        var compactor = new ConversationHistoryCompactor(client((m,t) -> { fail("must not request"); return null; }));
        assertFalse(compactor.compact(history, 3, 12000));
        history.add(Message.tool("orphan", "bad"), ConversationHistory.Origin.TOOL);
        assertThrows(IllegalArgumentException.class, () -> compactor.compact(history, 3, 12000));
    }
}
