package cn.edu.sit.agent.history;

import cn.edu.sit.agent.memory.*;
import cn.edu.sit.agent.llm.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ConversationLedgerTest {
    @TempDir Path directory;
    private ConversationHistory.Item user(String text) { return new ConversationHistory.Item(Message.user(text), ConversationHistory.Origin.USER); }
    @Test void checkpointsAreAppendOnlyAndResumeUsesLatestViewThenSubsequentMessages() throws Exception {
        var ledger = new ConversationLedger(new StoragePaths(directory), "A");
        ledger.message("main", user("original"));
        Path file = directory.resolve("history/" + ledger.sessionId() + ".jsonl"); byte[] original = Files.readAllBytes(file);
        ledger.event("main", "view_checkpoint", List.of(user("checkpoint")));
        ledger.message("main", user("after"));
        assertArrayEquals(original, Arrays.copyOf(Files.readAllBytes(file), original.length));
        var result = ledger.restore(ledger.sessionId(), "main");
        assertEquals(List.of("checkpoint", "after"), result.view().stream().map(i -> i.message().content()).toList());
    }
    @Test void clearDoesNotDeleteOldBytesButPreventsOldContextFromReappearing() throws Exception {
        var ledger = new ConversationLedger(new StoragePaths(directory), "A");
        ledger.message("main", user("old")); ledger.event("main", "history_clear", List.of()); ledger.message("main", user("new"));
        assertEquals(List.of(user("new")), ledger.restore(ledger.sessionId(), "main").view());
        assertTrue(Files.readString(directory.resolve("history/" + ledger.sessionId() + ".jsonl")).contains("old"));
    }
    @Test void interruptedToolCallsAreSettledWithoutAnyToolExecution() throws Exception {
        var ledger = new ConversationLedger(new StoragePaths(directory), "A"); ledger.message("main", user("goal"));
        ledger.message("main", new ConversationHistory.Item(Message.assistant(new ChatResponse("", "", List.of(new ToolCall("pending", "execute_command", "{}")), "tool_calls", null)), ConversationHistory.Origin.ASSISTANT));
        var restored = ledger.restore(ledger.sessionId(), "main");
        assertEquals(1, restored.interruptedCalls()); ConversationHistory.validate(restored.view());
        assertTrue(restored.view().get(2).message().content().contains("NOT_EXECUTED"));
    }
    @Test void brokenTailIsReportedButBrokenMiddleIsRejected() throws Exception {
        var ledger = new ConversationLedger(new StoragePaths(directory), "A"); ledger.message("main", user("kept"));
        Path file = directory.resolve("history/" + ledger.sessionId() + ".jsonl");
        Files.writeString(file, "{broken", StandardOpenOption.APPEND);
        var result = ledger.restore(ledger.sessionId(), "main"); assertTrue(result.brokenTail()); assertEquals(List.of(user("kept")), result.view());
        Files.writeString(file, "\n{another}\n", StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> ledger.restore(ledger.sessionId(), "main"));
    }
    @Test void taskActorsAndOtherProjectsCannotPolluteMainContext() throws Exception {
        var paths = new StoragePaths(directory); var first = new ConversationLedger(paths, "A");
        first.message("main", user("main")); first.message("plan/task", user("task-private"));
        assertEquals(List.of(user("main")), first.restore(first.sessionId(), "main").view());
        var same = new ConversationLedger(paths, "A"); assertTrue(same.sessions().contains(first.sessionId()));
        var other = new ConversationLedger(paths, "B"); assertFalse(other.sessions().contains(first.sessionId()));
        assertThrows(IOException.class, () -> other.restore(first.sessionId(), "main"));
        assertThrows(IOException.class, () -> same.restore("../../secret", "main"));
    }
    @Test void concurrentAppendsRemainWholeJsonRecordsWithOrderedSequences() throws Exception {
        var ledger = new ConversationLedger(new StoragePaths(directory), "A"); ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 40; i++) futures.add(pool.submit(() -> { try { ledger.message("main", user(UUID.randomUUID().toString())); } catch (IOException e) { throw new AssertionError(e); } }));
            for (Future<?> future : futures) future.get(5, TimeUnit.SECONDS);
            assertEquals(40, ledger.restore(ledger.sessionId(), "main").view().size());
        } finally { pool.shutdownNow(); }
    }
}
