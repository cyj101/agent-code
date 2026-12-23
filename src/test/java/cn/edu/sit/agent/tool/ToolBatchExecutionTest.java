package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.hitl.ApprovalResult;
import cn.edu.sit.agent.hitl.HitlToolRegistry;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.edu.sit.agent.tool.ToolExecutionResult.Error;
import static org.junit.jupiter.api.Assertions.*;

class ToolBatchExecutionTest {
    @TempDir Path project;
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(6);

    @Test
    void readsOverlapAndResultsKeepInputOrderAfterOutOfOrderCompletion() throws Exception {
        var tools = new ToolRegistry();
        var concurrent = new CyclicBarrier(3);
        var secondFinished = new CountDownLatch(1);
        var thirdFinished = new CountDownLatch(1);
        tools.register(tool("read_file", args -> {
            concurrent.await(3, TimeUnit.SECONDS);
            String path = (String) args.get("path");
            if ("b".equals(path)) await(thirdFinished);
            if ("a".equals(path)) await(secondFinished);
            return path;
        }));
        var ends = new ArrayList<String>();
        var ordered = new ArrayList<String>();
        var result = tools.executeBatch(List.of(call("a", "read_file"), call("b", "read_file"), call("c", "read_file")),
                TEST_TIMEOUT, new ToolBatchObserver() {
                    @Override public void onGroup(List<ToolCall> calls, boolean parallel) {
                        assertTrue(parallel);
                        assertEquals(3, calls.size());
                    }
                    @Override public void onFinish(ToolExecutionResult result) {
                        ends.add(result.id());
                        if ("c".equals(result.id())) thirdFinished.countDown();
                        if ("b".equals(result.id())) secondFinished.countDown();
                    }
                    @Override public void onResult(ToolExecutionResult result) { ordered.add(result.id()); }
                });
        assertEquals(List.of("c", "b", "a"), ends);
        assertEquals(List.of("a", "b", "c"), ordered);
        assertEquals(List.of("a", "b", "c"), result.results().stream().map(ToolExecutionResult::content).toList());
    }

    @Test
    void projectRoleViewsShareFourReadWorkers() throws Exception {
        var tools = new ToolRegistry();
        var entered = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        tools.register(tool("read_file", args -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            entered.countDown();
            try {
                await(release);
                return "read";
            } finally { active.decrementAndGet(); }
        }));
        var roleOne = tools.restrictedTo(Set.of("read_file"));
        var roleTwo = tools.restrictedTo(Set.of("read_file"));
        var callers = Executors.newFixedThreadPool(2);
        try {
            var calls = List.of(call("a", "read_file"), call("b", "read_file"), call("c", "read_file"));
            var a = callers.submit(() -> roleOne.executeBatch(calls, TEST_TIMEOUT, ToolBatchObserver.NO_OP));
            var b = callers.submit(() -> roleTwo.executeBatch(calls, TEST_TIMEOUT, ToolBatchObserver.NO_OP));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            release.countDown();
            assertTrue(a.get(5, TimeUnit.SECONDS).results().stream().allMatch(ToolExecutionResult::successful));
            assertTrue(b.get(5, TimeUnit.SECONDS).results().stream().allMatch(ToolExecutionResult::successful));
            assertEquals(4, peak.get());
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
    }

    @Test
    void writeBarrierPreservesTwoEditsAndReadBeforeAndAfterSnapshots() throws Exception {
        Files.writeString(project.resolve("note.txt"), "first\nsecond\n");
        var tools = ToolRegistry.forProject(project);
        var result = tools.executeBatch(List.of(read("before"), edit("edit1", "first", "FIRST"),
                        edit("edit2", "second", "SECOND"), read("after")), TEST_TIMEOUT, ToolBatchObserver.NO_OP);
        assertTrue(result.results().stream().allMatch(ToolExecutionResult::successful));
        assertTrue(result.results().get(0).content().contains("first"));
        assertFalse(result.results().get(0).content().contains("FIRST"));
        assertTrue(result.results().get(3).content().contains("FIRST"));
        assertTrue(result.results().get(3).content().contains("SECOND"));
        assertEquals("FIRST\nSECOND\n", Files.readString(project.resolve("note.txt")));
    }

    @Test
    void concurrentRoleBatchesDoNotLoseSameFileEdits() throws Exception {
        Files.writeString(project.resolve("note.txt"), "first\nsecond\n");
        var tools = ToolRegistry.forProject(project);
        var left = tools.restrictedTo(Set.of("edit_file"));
        var right = tools.restrictedTo(Set.of("edit_file"));
        var callers = Executors.newFixedThreadPool(2);
        try {
            var a = callers.submit(() -> left.executeBatch(List.of(edit("edit1", "first", "FIRST")),
                    TEST_TIMEOUT, ToolBatchObserver.NO_OP));
            var b = callers.submit(() -> right.executeBatch(List.of(edit("edit2", "second", "SECOND")),
                    TEST_TIMEOUT, ToolBatchObserver.NO_OP));
            assertTrue(a.get(5, TimeUnit.SECONDS).results().get(0).successful());
            assertTrue(b.get(5, TimeUnit.SECONDS).results().get(0).successful());
        } finally {
            callers.shutdownNow();
        }
        assertEquals("FIRST\nSECOND\n", Files.readString(project.resolve("note.txt")));
    }

    @Test
    void timeoutKeepsCompletedReadsAndSettlesRunningAndUndispatchedCalls() throws Exception {
        var tools = new ToolRegistry();
        var cancelled = new CountDownLatch(1);
        var writes = new AtomicInteger();
        tools.register(tool("read_file", args -> {
            if (args.get("path").equals("quick")) return "completed";
            try (var hook = CancellationContext.onCancel(cancelled::countDown)) {
                await(cancelled);
                CancellationContext.throwIfCancelled();
                return "unexpected";
            }
        }));
        tools.register(tool("edit_file", args -> { writes.incrementAndGet(); return "write"; }));
        var observed = new ArrayList<String>();
        var token = new CancellationToken();
        try (var scope = CancellationContext.bind(token)) {
            var result = tools.executeBatch(List.of(call("slow", "read_file"), call("quick", "read_file"),
                    call("write", "edit_file")), Duration.ofMillis(700), new ToolBatchObserver() {
                @Override public void onResult(ToolExecutionResult result) { observed.add(result.id()); }
            });
            assertFalse(result.cancelled());
            assertFalse(result.uncertainSideEffects());
            assertEquals(List.of(Error.TIMEOUT, Error.NONE, Error.TIMEOUT),
                    result.results().stream().map(ToolExecutionResult::error).toList());
            assertTrue(result.results().get(0).content().contains("结果未确认"));
            assertTrue(result.results().get(2).content().contains("未执行"));
            assertTrue(cancelled.await(2, TimeUnit.SECONDS));
            assertFalse(token.isCancellationRequested());
        }
        assertEquals(List.of("slow", "quick", "write"), observed);
        assertEquals(0, writes.get());
    }

    @Test
    void serialTimeoutCancelsAnActiveCommandAndStopsLaterGroups() throws Exception {
        var tools = new ToolRegistry();
        var cancelled = new CountDownLatch(1);
        var reads = new AtomicInteger();
        tools.register(tool("execute_command", args -> {
            try (var hook = CancellationContext.onCancel(cancelled::countDown)) {
                await(cancelled);
                throw new InterruptedIOException();
            }
        }));
        tools.register(tool("read_file", args -> { reads.incrementAndGet(); return "read"; }));
        var result = tools.executeBatch(List.of(call("command", "execute_command"), call("after", "read_file")),
                Duration.ofMillis(700), ToolBatchObserver.NO_OP);
        assertTrue(result.uncertainSideEffects());
        assertFalse(result.cancelled());
        assertEquals(List.of(Error.TIMEOUT, Error.TIMEOUT),
                result.results().stream().map(ToolExecutionResult::error).toList());
        assertTrue(cancelled.await(2, TimeUnit.SECONDS));
        assertEquals(0, reads.get());
    }

    @Test
    void serialReadTimeoutDoesNotMarkProjectStateAsUncertain() throws Exception {
        var tools = new ToolRegistry();
        tools.register(tool("web_fetch", false, args -> { throw new ToolException(Error.TIMEOUT, "Fetch timed out"); }));
        tools.register(tool("read_file", args -> "local evidence"));
        var batch = tools.executeBatch(List.of(call("remote", "web_fetch"), call("local", "read_file")),
                TEST_TIMEOUT, ToolBatchObserver.NO_OP);
        assertEquals(List.of(Error.TIMEOUT, Error.NONE), batch.results().stream().map(ToolExecutionResult::error).toList());
        assertFalse(batch.uncertainSideEffects());
    }

    @Test
    void approvalWaitIsExcludedAndScopedAllowAllSurvivesBatchThreadBinding() throws Exception {
        Files.writeString(project.resolve("note.txt"), "first\nsecond\n");
        var prompts = new AtomicInteger();
        var hitl = new HitlToolRegistry(request -> {
            prompts.incrementAndGet();
            try {
                Thread.sleep(1050);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            return ApprovalResult.of(ApprovalResult.Decision.APPROVE_ALL);
        }, null);
        var tools = ToolRegistry.forProject(project).withHitl(hitl);
        var token = new CancellationToken();
        try (var task = hitl.beginTask(token); var binding = CancellationContext.bind(token)) {
            var result = tools.executeBatch(List.of(edit("a", "first", "FIRST"), edit("b", "second", "SECOND")),
                    Duration.ofMillis(800), ToolBatchObserver.NO_OP);
            assertTrue(result.results().stream().allMatch(ToolExecutionResult::successful), result.toString());
        }
        assertEquals(1, prompts.get());
        assertEquals("FIRST\nSECOND\n", Files.readString(project.resolve("note.txt")));
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("test synchronization timed out");
    }

    private static ToolCall call(String id, String tool) throws Exception {
        return new ToolCall(id, tool, Json.write(Map.of("path", id)));
    }

    private static ToolCall read(String id) { return new ToolCall(id, "read_file", "{\"path\":\"note.txt\"}"); }

    private static ToolCall edit(String id, String before, String after) throws Exception {
        return new ToolCall(id, "edit_file", Json.write(Map.of("path", "note.txt", "old_text", before, "new_text", after)));
    }

    private static Tool tool(String name, Body body) {
        return tool(name, true, body);
    }

    private static Tool tool(String name, boolean mayChangeState, Body body) {
        return new Tool() {
            @Override public String name() { return name; }
            @Override public String description() { return "Batch test tool"; }
            @Override public boolean mayChangeState() { return mayChangeState; }
            @Override public JsonNode parameters() {
                return Json.parseUnchecked("{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}");
            }
            @Override public String execute(Map<String, Object> args) throws Exception { return body.run(args); }
        };
    }

    @FunctionalInterface
    private interface Body { String run(Map<String, Object> args) throws Exception; }
}
