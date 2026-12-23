package cn.edu.sit.agent.hitl;

import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.policy.AuditLog;
import cn.edu.sit.agent.policy.CommandGuard;
import cn.edu.sit.agent.policy.PolicyException;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.runtime.CancellationToken;
import cn.edu.sit.agent.tool.ToolException;
import cn.edu.sit.agent.tool.ToolExecutionResult;
import cn.edu.sit.agent.util.Json;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static cn.edu.sit.agent.hitl.ApprovalResult.Decision;
import static cn.edu.sit.agent.policy.AuditLog.Approver;
import static cn.edu.sit.agent.policy.AuditLog.Outcome;
import static cn.edu.sit.agent.policy.AuditLog.Stage;

/**
 * Approval interceptor shared by the base registry and its role-scoped views.
 */
public final class HitlToolRegistry
{
    private static final Set<String> AUDITED_COMMAND_NAMES = Set.of("cd", "echo", "git", "java", "javac",
            "mvn", "pwd", "ver", "rm", "rmdir", "del", "shutdown");
    private final HitlHandler handler;
    private final AuditLog audit;
    private final Map<CancellationToken, TaskScope> active = new ConcurrentHashMap<>();
    private volatile ApprovalPolicy policy = ApprovalPolicy.ASK;

    public HitlToolRegistry(HitlHandler handler, AuditLog audit)
    {
        this.handler = Objects.requireNonNull(handler);
        this.audit = audit;
    }

    public ApprovalPolicy policy()
    {
        return policy;
    }

    public void setPolicy(ApprovalPolicy policy)
    {
        this.policy = Objects.requireNonNull(policy);
    }

    public Scope beginTask(CancellationToken token)
    {
        var state = new TaskScope(policy);
        if (active.putIfAbsent(token, state) != null) throw new IllegalStateException("任务审批已初始化");
        return () -> active.remove(token, state);
    }

    public boolean applies(String tool)
    {
        return ApprovalPolicy.risk(tool) != ApprovalPolicy.Risk.LOW;
    }

    public ToolExecutionResult execute(ToolCall call, Preparation preparation, Execution execution)
            throws InterruptedIOException
    {
        String auditId = UUID.randomUUID().toString();
        var risk = ApprovalPolicy.risk(call.name());
        ToolCall effective = call;
        Prepared prepared;
        String preview = call.name().startsWith("mcp__") ? "mcp-operation"
                : "execute_command".equals(call.name()) ? "command=[hidden]" : "file-operation";
        Approver approver = Approver.policy;
        String decisionText = "";
        try
        {
            prepared = prepare(call, preparation);
            preview = argumentsPreview(call.name(), prepared.arguments());
            var token = CancellationContext.taskToken();
            TaskScope state = token == null ? null : active.get(token);
            if (state == null) state = new TaskScope(policy);
            boolean auto = "execute_command".equals(call.name()) && state.policy == ApprovalPolicy.AUTO;
            String command = auto ? (String) prepared.arguments().get("command") : null;
            if (state.allowed(call.name()))
            {
                approver = Approver.hitl;
                decisionText = "approve_all";
            } else if (auto && state.policy.autoAllowsCommand(command))
            {
                state.resetDenials();
                decisionText = "auto_rule";
            } else
            {
                if (auto && !state.escalate())
                {
                    return denied(call, auditId, risk, preview, approver, "auto_block",
                            "自动策略未放行，可采用项目内只读工具或向用户说明。", ToolExecutionResult.Error.APPROVAL_REQUIRED);
                }
                approver = Approver.hitl;
                CancellationContext.throwIfCancelled();
                var displayed = new ToolCall(call.id(), call.name(), Json.write(prepared.arguments()));
                var request = new ApprovalRequest(displayed, risk, prepared.target(),
                        auto ? "自动策略连续 3 次未放行" : "");
                ApprovalResult response;
                try (var pause = CancellationContext.pauseExecutionBudget())
                {
                    response = handler.request(request);
                }
                CancellationContext.throwIfCancelled();
                decisionText = response.decision().name().toLowerCase(java.util.Locale.ROOT);
                switch (response.decision())
                {
                    case REJECT ->
                    {
                        return denied(call, auditId, risk, preview, approver, decisionText,
                                "用户拒绝，未执行。", ToolExecutionResult.Error.APPROVAL_REJECTED);
                    }
                    case SKIP ->
                    {
                        return denied(call, auditId, risk, preview, approver, decisionText,
                                "用户跳过，未执行。", ToolExecutionResult.Error.NOT_EXECUTED);
                    }
                    case MODIFY ->
                    {
                        effective = new ToolCall(call.id(), call.name(), response.modifiedArguments());
                        prepared = prepare(effective, preparation);
                        preview = argumentsPreview(call.name(), prepared.arguments());
                    }
                    case APPROVE_ALL -> state.allow(call.name());
                    case APPROVE ->
                    {
                    }
                }
            }

            CancellationContext.throwIfCancelled();
            record(auditId, effective, risk, preview, Stage.start, Outcome.allow, approver, decisionText);
            CancellationContext.throwIfCancelled();
            ToolExecutionResult result = execution.run(effective, prepared);
            Outcome outcome = result.successful() ? Outcome.allow
                    : result.error() == ToolExecutionResult.Error.PERMISSION ? Outcome.deny : Outcome.error;
            if (!finish(auditId, effective, risk, preview, outcome, approver, result.error().name()))
            {
                return ToolExecutionResult.of(effective, result.content() + "\n审计结果写入失败，请核对实际状态。", result.error());
            }
            return result;
        } catch (ToolException invalid)
        {
            boolean blocked = invalid.error() == ToolExecutionResult.Error.PERMISSION
                    || invalid.error() == ToolExecutionResult.Error.UNKNOWN_TOOL;
            boolean logged = finish(auditId, effective, risk, preview, blocked ? Outcome.deny : Outcome.error,
                    blocked ? Approver.policy : approver, invalid.error().name());
            return ToolExecutionResult.of(effective, appendAuditNotice(invalid.getMessage(), logged), invalid.error());
        } catch (InterruptedIOException cancelled)
        {
            finish(auditId, effective, risk, preview, Outcome.error, approver, "CANCELLED");
            throw cancelled;
        } catch (IOException | SecurityException auditFailure)
        {
            return ToolExecutionResult.of(effective, "审计不可用，操作未启动。", ToolExecutionResult.Error.EXECUTION_ERROR);
        } catch (RuntimeException failure)
        {
            boolean logged = finish(auditId, effective, risk, preview, Outcome.error, approver, "APPROVAL_ERROR");
            return ToolExecutionResult.of(effective, appendAuditNotice("审批或工具执行异常，请核对实际状态。", logged),
                    ToolExecutionResult.Error.EXECUTION_ERROR);
        }
    }

    private static Prepared prepare(ToolCall candidate, Preparation preparation) throws ToolException
    {
        Prepared prepared = preparation.validate(candidate);
        if ("execute_command".equals(candidate.name()))
        {
            try
            {
                CommandGuard.check((String) prepared.arguments().get("command"));
            } catch (PolicyException denied)
            {
                throw new ToolException(ToolExecutionResult.Error.PERMISSION, denied.getMessage());
            }
        }
        return prepared;
    }

    private ToolExecutionResult denied(ToolCall call, String auditId, ApprovalPolicy.Risk risk, String preview,
                                       Approver approver, String decision, String message,
                                       ToolExecutionResult.Error error)
    {
        boolean logged = finish(auditId, call, risk, preview, Outcome.deny, approver, decision);
        return ToolExecutionResult.of(call, appendAuditNotice(message, logged), error);
    }

    private void record(String id, ToolCall call, ApprovalPolicy.Risk risk, String preview, Stage stage,
                        Outcome outcome, Approver approver, String detail) throws IOException
    {
        if (audit != null) audit.append(id, call.name(), risk.name(), preview, stage, outcome, approver, detail);
    }

    private boolean finish(String id, ToolCall call, ApprovalPolicy.Risk risk, String preview, Outcome outcome,
                           Approver approver, String detail)
    {
        boolean interrupted = Thread.interrupted();
        try
        {
            record(id, call, risk, preview, Stage.finish, outcome, approver, detail);
            return true;
        } catch (IOException | SecurityException failed)
        {
            return false;
        } finally
        {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static String appendAuditNotice(String message, boolean logged)
    {
        return logged ? message : message + " 审计记录写入失败。";
    }

    // Preserve operation metadata without duplicating file contents or arbitrary command arguments.
    private static String argumentsPreview(String tool, Map<String, Object> arguments)
    {
        if (tool.startsWith("mcp__")) return "mcp-operation";
        if ("execute_command".equals(tool))
        {
            String command = ((String) arguments.get("command")).strip();
            String name = command.split("\\s+", 2)[0].toLowerCase(java.util.Locale.ROOT);
            return AUDITED_COMMAND_NAMES.contains(name) ? "command=" + name : "command=[hidden]";
        }
        Object type = arguments.get("type");
        return Set.of("java", "python", "node").contains(Objects.toString(type, ""))
                ? "type=" + type : "file-operation";
    }

    private static final class TaskScope
    {
        private final ApprovalPolicy policy;
        private final Set<String> allowed = new HashSet<>();
        private int denials;

        TaskScope(ApprovalPolicy policy)
        {
            this.policy = policy;
        }

        synchronized boolean allowed(String name)
        {
            return allowed.contains(name);
        }

        synchronized void allow(String name)
        {
            allowed.add(name);
        }

        synchronized void resetDenials()
        {
            denials = 0;
        }

        synchronized boolean escalate()
        {
            if (++denials < 3) return false;
            denials = 0;
            return true;
        }
    }

    public record Prepared(Map<String, Object> arguments, Path target)
    {
        public Prepared
        {
            arguments = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(arguments));
        }
    }

    @FunctionalInterface
    public interface Preparation
    {
        Prepared validate(ToolCall call) throws ToolException;
    }

    @FunctionalInterface
    public interface Execution
    {
        ToolExecutionResult run(ToolCall call, Prepared prepared) throws InterruptedIOException;
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable
    {
        @Override
        void close();
    }
}
