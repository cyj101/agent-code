package cn.edu.sit.agent.hitl;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.policy.AuditLog;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.Tool;
import cn.edu.sit.agent.tool.ToolException;
import cn.edu.sit.agent.tool.ToolExecutionResult;
import cn.edu.sit.agent.tool.ToolRegistry;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.edu.sit.agent.hitl.ApprovalResult.Decision;
import static cn.edu.sit.agent.tool.ToolExecutionResult.Error;
import static org.junit.jupiter.api.Assertions.*;

class HitlToolRegistryTest {
    @TempDir Path temporary;

    @Test
    void classifiesBuiltinRisksAndRetainsOrdinaryRegistryBehavior() throws Exception {
        assertEquals(ApprovalPolicy.Risk.LOW, ApprovalPolicy.risk("read_file"));
        assertEquals(ApprovalPolicy.Risk.MEDIUM, ApprovalPolicy.risk("create_project"));
        assertEquals(ApprovalPolicy.Risk.MEDIUM, ApprovalPolicy.risk("edit_file"));
        assertEquals(ApprovalPolicy.Risk.HIGH, ApprovalPolicy.risk("execute_command"));
        var normal = ToolRegistry.forProject(temporary);
        var gated = normal.withHitl(new HitlToolRegistry(request -> fail("no approval required"), null));
        assertEquals(normal.definitions(), gated.definitions());
        var call = new ToolCall("1", "echo", "{\"text\":\"hello\"}");
        assertEquals(normal.execute(call), gated.execute(call));
        assertTrue(normal.execute(write("normal.txt", "normal content")).successful());
        assertEquals("normal content", Files.readString(temporary.resolve("normal.txt")));
    }

    @Test
    void denyAndSkipDoNotRunWriteAndAreAuditedSeparately() throws Exception {
        var audit = new AuditLog(temporary.resolve("logs"));
        var decisions = new java.util.ArrayDeque<>(List.of(Decision.REJECT, Decision.SKIP));
        var controller = new HitlToolRegistry(request -> {
            assertEquals(ApprovalPolicy.Risk.MEDIUM, request.risk());
            assertTrue(request.target().startsWith(temporary.toAbsolutePath()));
            return ApprovalResult.of(decisions.removeFirst());
        }, audit);
        var tools = ToolRegistry.forProject(temporary).withHitl(controller);

        var rejected = tools.execute(write("no.txt", "PRIVATE_WRITE_BODY"));
        var skipped = tools.execute(write("skip.txt", "PRIVATE_WRITE_BODY"));
        assertEquals(Error.APPROVAL_REJECTED, rejected.error());
        assertEquals(Error.NOT_EXECUTED, skipped.error());
        assertFalse(Files.exists(temporary.resolve("no.txt")));
        assertFalse(Files.exists(temporary.resolve("skip.txt")));
        var records = audit.recent(10);
        assertEquals(List.of("skip", "reject"), records.stream().map(AuditLog.Entry::detail).toList());
        assertTrue(records.stream().allMatch(row -> row.approver() == AuditLog.Approver.hitl
                && row.outcome() == AuditLog.Outcome.deny));
        assertFalse(records.toString().contains("PRIVATE_WRITE_BODY"));
    }

    @Test
    void approveAllScopeIsOneToolAndOneTaskAcrossRoleViews() throws Exception {
        var prompts = new AtomicInteger();
        var audit = new AuditLog(temporary.resolve("logs"));
        var controller = new HitlToolRegistry(request -> ApprovalResult.of(
                prompts.incrementAndGet() == 1 ? Decision.APPROVE_ALL : Decision.APPROVE), audit);
        var tools = ToolRegistry.forProject(temporary).withHitl(controller);
        var worker = tools.restrictedTo(Set.of("write_file"));
        var task = new CancellationToken();
        try (var run = controller.beginTask(task); var bound = CancellationContext.bind(task)) {
            assertTrue(tools.execute(write("one.txt", "one")).successful());
            assertTrue(worker.execute(write("two.txt", "two")).successful());
            var create = new ToolCall("project", "create_project", "{\"name\":\"sample\",\"type\":\"python\"}");
            assertEquals(Error.PERMISSION, worker.execute(create).error());
            assertTrue(tools.execute(create).successful());
            assertEquals(2, prompts.get());
        }
        var next = new CancellationToken();
        try (var run = controller.beginTask(next); var bound = CancellationContext.bind(next)) {
            assertTrue(worker.execute(write("three.txt", "three")).successful());
            assertEquals(3, prompts.get());
        }
        assertEquals(4, audit.recent(20).stream().filter(row -> row.stage() == AuditLog.Stage.start).count());
    }

    @Test
    void replacementPreservesCallIdentityAndRevalidatesSchemaAndPaths() throws Exception {
        var replacements = new java.util.ArrayDeque<>(List.of(
                "{\"path\":\"replacement.txt\",\"content\":\"new\"}",
                "{\"path\":\"../escape.txt\",\"content\":\"unsafe\"}",
                "{\"command\":\"echo invalid for file schema\"}"));
        var tools = ToolRegistry.forProject(temporary).withHitl(
                new HitlToolRegistry(request -> ApprovalResult.modify(replacements.remove()), null));
        var result = tools.execute(write("original.txt", "old"));
        assertTrue(result.successful());
        assertEquals("write", result.id());
        assertEquals("replacement.txt", Json.parse(result.argumentsJson()).path("path").asText());
        assertEquals("new", Files.readString(temporary.resolve("replacement.txt")));
        assertFalse(Files.exists(temporary.resolve("original.txt")));
        assertEquals(Error.PERMISSION, tools.execute(write("valid.txt", "test")).error());
        assertEquals(Error.INVALID_ARGUMENT, tools.execute(write("valid.txt", "test")).error());
        assertFalse(Files.exists(temporary.resolve("valid.txt")));
    }

    @Test
    void hardDenyPrecedesApprovalsAndAppliesToModifiedCommands() throws Exception {
        var audit = new AuditLog(temporary.resolve("logs"));
        var executions = new AtomicInteger();
        var approvals = new AtomicInteger();
        var tools = commandRegistry(executions).withHitl(new HitlToolRegistry(request -> {
            approvals.incrementAndGet();
            return ApprovalResult.modify("{\"command\":\"shutdown /?\"}");
        }, audit));
        assertEquals(Error.PERMISSION, tools.execute(command("shutdown /?")).error());
        assertEquals(0, approvals.get());
        assertEquals(Error.PERMISSION, tools.execute(command("echo safe")).error());
        assertEquals(1, approvals.get());
        assertEquals(0, executions.get());
        assertTrue(audit.recent(10).stream().allMatch(row -> row.approver() == AuditLog.Approver.policy
                && row.outcome() == AuditLog.Outcome.deny));
    }

    @Test
    void autoEscalatesOnThirdConsecutiveDenialAndResetsOnNewTask() throws Exception {
        var approvals = new AtomicInteger();
        var executions = new AtomicInteger();
        var hitl = new HitlToolRegistry(request -> {
            assertFalse(request.note().isEmpty());
            approvals.incrementAndGet();
            return ApprovalResult.of(Decision.APPROVE);
        }, null);
        hitl.setPolicy(ApprovalPolicy.AUTO);
        var tools = commandRegistry(executions).withHitl(hitl);
        var first = new CancellationToken();
        try (var scope = hitl.beginTask(first); var bound = CancellationContext.bind(first)) {
            assertEquals(Error.APPROVAL_REQUIRED, tools.execute(command("git status --short")).error());
            assertEquals(Error.APPROVAL_REQUIRED, tools.execute(command("git status --short")).error());
            assertTrue(tools.execute(command("echo safe")).successful());
            assertEquals(Error.APPROVAL_REQUIRED, tools.execute(command("git status --short")).error());
            assertEquals(Error.APPROVAL_REQUIRED, tools.execute(command("git status --short")).error());
            assertTrue(tools.execute(command("git status --short")).successful());
            assertEquals(1, approvals.get());
            assertEquals(2, executions.get());
            assertEquals(Error.APPROVAL_REQUIRED, tools.execute(command("git status --short")).error());
        }
        var next = new CancellationToken();
        try (var scope = hitl.beginTask(next); var bound = CancellationContext.bind(next)) {
            assertEquals(Error.APPROVAL_REQUIRED, tools.execute(command("git status --short")).error());
            assertEquals(Error.APPROVAL_REQUIRED, tools.execute(command("git status --short")).error());
            assertEquals(1, approvals.get());
        }
    }

    @Test
    void approvalWaitLeavesProjectLockFreeAndCancellationPreventsExecution() throws Exception {
        Files.writeString(temporary.resolve("read.txt"), "readable");
        var entered = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var audit = new AuditLog(temporary.resolve("logs"));
        var tools = ToolRegistry.forProject(temporary).withHitl(new HitlToolRegistry(request -> {
            entered.countDown();
            try {
                if (!released.await(4, TimeUnit.SECONDS)) throw new InterruptedIOException("approval timeout");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted");
            }
            return ApprovalResult.of(Decision.APPROVE);
        }, audit));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        var token = new CancellationToken();
        try {
            var writing = executor.submit(() -> {
                try (var bound = CancellationContext.bind(token)) {
                    assertThrows(InterruptedIOException.class, () -> tools.execute(write("cancel.txt", "body")));
                }
            });
            assertTrue(entered.await(4, TimeUnit.SECONDS));
            var read = executor.submit(() -> tools.execute(new ToolCall("read", "read_file", "{\"path\":\"read.txt\"}")));
            assertTrue(read.get(2, TimeUnit.SECONDS).successful());
            token.cancel();
            released.countDown();
            writing.get(2, TimeUnit.SECONDS);
        } finally {
            released.countDown();
            executor.shutdownNow();
        }
        assertFalse(Files.exists(temporary.resolve("cancel.txt")));
        assertEquals("CANCELLED", audit.recent(1).get(0).detail());
    }

    @Test
    void auditDistinguishesApprovedStartFromFailedExecutionAndRequiresWritableAudit() throws Exception {
        var executions = new AtomicInteger();
        var base = commandRegistry(executions);
        var audit = new AuditLog(temporary.resolve("logs"));
        HitlHandler allow = request -> ApprovalResult.of(Decision.APPROVE);
        var tool = base.withHitl(new HitlToolRegistry(allow, audit));
        assertEquals(Error.NON_ZERO_EXIT, tool.execute(command("echo simulated_failure")).error());
        var entries = audit.recent(2);
        assertEquals(entries.get(0).callId(), entries.get(1).callId());
        assertEquals(AuditLog.Outcome.error, entries.get(0).outcome());
        assertEquals(AuditLog.Stage.finish, entries.get(0).stage());
        assertEquals(AuditLog.Stage.start, entries.get(1).stage());
        assertEquals(AuditLog.Outcome.allow, entries.get(1).outcome());

        Path blockedRoot = Files.writeString(temporary.resolve("not-a-directory"), "x");
        var blocked = base.withHitl(new HitlToolRegistry(allow, new AuditLog(blockedRoot)));
        assertEquals(Error.EXECUTION_ERROR, blocked.execute(command("echo safe")).error());
        assertEquals(1, executions.get());
    }

    private static ToolRegistry commandRegistry(AtomicInteger executions) {
        var tools = new ToolRegistry();
        tools.register(new Tool() {
            @Override public String name() { return "execute_command"; }
            @Override public String description() { return "Test command without a shell"; }
            @Override public JsonNode parameters() {
                return Json.parseUnchecked("""
                        {"type":"object","properties":{"command":{"type":"string"}},
                        "required":["command"],"additionalProperties":false}
                        """);
            }
            @Override public String execute(Map<String, Object> args) throws ToolException {
                executions.incrementAndGet();
                if (args.get("command").equals("echo simulated_failure")) throw new ToolException(Error.NON_ZERO_EXIT, "failed");
                return "test command completed";
            }
        });
        return tools;
    }

    private static ToolCall command(String command) throws Exception {
        return new ToolCall("command", "execute_command", Json.write(Map.of("command", command)));
    }

    private static ToolCall write(String path, String content) throws Exception {
        return new ToolCall("write", "write_file", Json.write(Map.of("path", path, "content", content)));
    }
}
