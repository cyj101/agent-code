package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.hitl.HitlToolRegistry;
import cn.edu.sit.agent.llm.ToolCall;
import cn.edu.sit.agent.llm.ToolSpec;
import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.policy.PolicyException;
import cn.edu.sit.agent.rag.CodeRetriever;
import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.InterruptedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Shared execution boundary for single calls and model tool batches.
 */
public final class ToolRegistry
{
    public static final Set<String> PARALLEL_SAFE_TOOLS = Set.of("echo", "read_file", "list_dir");
    private final Map<String, Entry> tools = new TreeMap<>();
    private final ToolArgumentValidator validator = new ToolArgumentValidator();
    private final ReentrantReadWriteLock executionLock;
    private final ToolResultOffloader offloader;
    private final boolean restricted;
    private final HitlToolRegistry hitl;
    private final ToolBatchExecutor batches;

    public ToolRegistry()
    {
        this(null);
    }

    public ToolRegistry(ToolResultOffloader offloader)
    {
        this(offloader, new ReentrantReadWriteLock(true), false, null, new ToolBatchExecutor());
    }

    private ToolRegistry(ToolResultOffloader offloader, ReentrantReadWriteLock executionLock, boolean restricted,
                         HitlToolRegistry hitl, ToolBatchExecutor batches)
    {
        this.offloader = offloader;
        this.executionLock = executionLock;
        this.restricted = restricted;
        this.hitl = hitl;
        this.batches = batches;
    }

    /**
     * A fixed capability snapshot sharing the original registry's project execution lock.
     */
    public synchronized ToolRegistry restrictedTo(Set<String> allowed)
    {
        Set<String> names = Set.copyOf(allowed);
        ToolRegistry view = new ToolRegistry(offloader, executionLock, true, hitl, batches);
        tools.forEach((name, entry) ->
        {
            if (names.contains(name)) view.tools.put(name, entry);
        });
        return view;
    }

    public synchronized ToolRegistry withHitl(HitlToolRegistry interceptor)
    {
        ToolRegistry view = new ToolRegistry(offloader, executionLock, restricted, Objects.requireNonNull(interceptor), batches);
        view.tools.putAll(tools);
        return view;
    }

    public static ToolRegistry forProject(Path root)
    {
        return forProject(root, null);
    }

    public static ToolRegistry forProject(Path root, CodeRetriever retriever)
    {
        PathGuard guard = new PathGuard(root);
        if (retriever != null && !guard.root().equals(retriever.projectRoot()))
        {
            throw new IllegalArgumentException("代码索引与工具的项目根目录不一致");
        }
        ToolRegistry registry = new ToolRegistry(new ToolResultOffloader(guard));
        registry.register(new EchoTool());
        registry.register(new ListDirTool(guard));
        registry.register(new ReadFileTool(guard));
        registry.register(new WriteFileTool(guard));
        registry.register(new EditFileTool(guard));
        registry.register(new ExecuteCommandTool(guard));
        registry.register(new CreateProjectTool(guard));
        registry.register(new GlobFilesTool(guard));
        registry.register(new GrepCodeTool(guard));
        registry.register(new SearchCodeTool(retriever));
        return registry;
    }

    public static ToolRegistry forProject(Path root, CodeRetriever retriever, AgentConfig config)
    {
        ToolRegistry registry = forProject(root, retriever);
        WebTools.register(registry, config);
        return registry;
    }

    public synchronized void register(Tool tool)
    {
        if (restricted) throw new UnsupportedOperationException("受限工具策略不可修改");
        Objects.requireNonNull(tool);
        if (!tool.name().matches("[A-Za-z_][A-Za-z0-9_-]*"))
        {
            throw new IllegalArgumentException("Invalid tool name");
        }
        ToolSpec spec = new ToolSpec(tool.name(), tool.description(), tool.parameters());
        if (tools.putIfAbsent(spec.name(), new Entry(tool, spec)) != null)
        {
            throw new IllegalArgumentException("Tool already registered");
        }
    }

    /** Atomically publishes one server generation. A stale manager cannot replace another owner's tools. */
    public synchronized void replaceMcpTools(List<? extends Tool> previous, List<? extends Tool> replacement)
    {
        if (restricted) throw new UnsupportedOperationException("受限工具策略不可修改");
        var owned = new java.util.HashSet<String>();
        for (Tool prior : previous) {
            Entry entry = tools.get(prior.name());
            if (!prior.name().startsWith("mcp__") || entry == null || entry.tool() != prior)
                throw new IllegalArgumentException("MCP 工具注册已变化");
            owned.add(prior.name());
        }
        var next = new TreeMap<String, Entry>();
        for (Tool tool : replacement) {
            String name = tool.name();
            if (!name.matches("mcp__[A-Za-z0-9_-]+") || name.length() > 64
                    || tools.containsKey(name) && !owned.contains(name)
                    || next.putIfAbsent(name, new Entry(tool, new ToolSpec(name, tool.description(), tool.parameters()))) != null)
                throw new IllegalArgumentException("MCP 工具名称无效或冲突");
        }
        owned.forEach(tools::remove);
        tools.putAll(next);
    }

    public synchronized Optional<Tool> find(String name)
    {
        Entry entry = tools.get(name);
        return entry == null ? Optional.empty() : Optional.of(entry.tool());
    }

    boolean mayChangeState(String name)
    {
        return !PARALLEL_SAFE_TOOLS.contains(name) && find(name).map(Tool::mayChangeState).orElse(true);
    }

    public synchronized List<ToolSpec> definitions()
    {
        return tools.values().stream().map(Entry::spec).toList();
    }

    public BatchResult executeBatch(List<ToolCall> calls, ToolBatchObserver observer)
    {
        return executeBatch(calls, ToolBatchExecutor.configuredTimeout(), observer);
    }

    public BatchResult executeBatch(List<ToolCall> calls, Duration timeout, ToolBatchObserver observer)
    {
        return batches.execute(this, calls, timeout, observer);
    }

    public record BatchResult(List<ToolExecutionResult> results, boolean cancelled, boolean uncertainSideEffects)
    {
        public BatchResult
        {
            results = List.copyOf(results);
        }
    }

    public ToolExecutionResult execute(ToolCall call) throws InterruptedIOException
    {
        return execute(call, () ->
        {
        });
    }

    ToolExecutionResult execute(ToolCall call, BeforeInvocation beforeInvocation) throws InterruptedIOException
    {
        CancellationContext.throwIfCancelled();
        Entry entry;
        synchronized (this)
        {
            entry = tools.get(call.name());
        }
        if (entry != null && hitl == null && call.name().startsWith("mcp__"))
            return ToolExecutionResult.of(call, "MCP 工具需要人工审批。", ToolExecutionResult.Error.APPROVAL_REQUIRED);
        if (hitl != null && hitl.applies(call.name()))
        {
            return hitl.execute(call, candidate -> prepare(entry, candidate),
                    (candidate, prepared) -> executePrepared(entry, candidate, prepared.arguments(), prepared, beforeInvocation));
        }
        if (entry == null)
        {
            if (restricted)
                return ToolExecutionResult.of(call, "当前角色无权使用该工具", ToolExecutionResult.Error.PERMISSION);
            return finish(ToolExecutionResult.of(call, "工具未注册", ToolExecutionResult.Error.UNKNOWN_TOOL));
        }
        Map<String, Object> arguments;
        try
        {
            arguments = validator.validate(call.arguments(), entry.spec().parameters());
        } catch (ToolException e)
        {
            return finish(ToolExecutionResult.of(call, e.getMessage(), e.error()));
        }
        return executePrepared(entry, call, arguments, null, beforeInvocation);
    }

    private HitlToolRegistry.Prepared prepare(Entry entry, ToolCall call) throws ToolException
    {
        if (entry == null)
        {
            throw new ToolException(restricted ? ToolExecutionResult.Error.PERMISSION : ToolExecutionResult.Error.UNKNOWN_TOOL,
                    restricted ? "当前角色无权使用该工具" : "工具未注册");
        }
        Map<String, Object> arguments = validator.validate(call.arguments(), entry.spec().parameters());
        try
        {
            return new HitlToolRegistry.Prepared(arguments, entry.tool().approvalTarget(arguments));
        } catch (PolicyException e)
        {
            throw new ToolException(ToolExecutionResult.Error.PERMISSION, e.getMessage());
        } catch (SecurityException e)
        {
            throw new ToolException(ToolExecutionResult.Error.PERMISSION, "工具没有所需访问权限");
        } catch (IllegalArgumentException e)
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "参数不符合工具要求");
        }
    }

    private ToolExecutionResult executePrepared(Entry entry, ToolCall call, Map<String, Object> arguments,
                                                HitlToolRegistry.Prepared approved, BeforeInvocation beforeInvocation)
            throws InterruptedIOException
    {
        Lock lock = PARALLEL_SAFE_TOOLS.contains(call.name()) ? executionLock.readLock() : executionLock.writeLock();
        boolean acquired = false;
        try
        {
            while (!(acquired = lock.tryLock(100, TimeUnit.MILLISECONDS)))
            {
                CancellationContext.throwIfCancelled();
            }
            CancellationContext.throwIfCancelled();
            try
            {
                if (approved != null && !Objects.equals(approved.target(), entry.tool().approvalTarget(arguments)))
                    throw new PolicyException("审批后操作目标发生变化，未执行");
                CancellationContext.throwIfCancelled();
                beforeInvocation.check();
                String result = entry.tool().execute(arguments);
                return finish(ToolExecutionResult.of(call, result == null ? "" : result, ToolExecutionResult.Error.NONE));
            } catch (ToolException e)
            {
                return finish(ToolExecutionResult.of(call, e.getMessage(), e.error()));
            } catch (PolicyException e)
            {
                return finish(ToolExecutionResult.of(call, e.getMessage(), ToolExecutionResult.Error.PERMISSION));
            } catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("工具执行被中断，结果未确认");
            } catch (InterruptedIOException e)
            {
                throw e;
            } catch (AccessDeniedException | SecurityException e)
            {
                return finish(ToolExecutionResult.of(call, "工具没有所需访问权限", ToolExecutionResult.Error.PERMISSION));
            } catch (java.nio.charset.CharacterCodingException e)
            {
                return finish(ToolExecutionResult.of(call, "文件不是有效的 UTF-8 文本，未改写文件", ToolExecutionResult.Error.INVALID_ARGUMENT));
            } catch (IllegalArgumentException e)
            {
                return finish(ToolExecutionResult.of(call, "参数不符合工具要求", ToolExecutionResult.Error.INVALID_ARGUMENT));
            } catch (Exception e)
            {
                return finish(ToolExecutionResult.of(call, "工具执行失败", ToolExecutionResult.Error.EXECUTION_ERROR));
            }
        } catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("等待工具执行锁时被中断");
        } finally
        {
            if (acquired)
            {
                lock.unlock();
            }
        }
    }

    private ToolExecutionResult finish(ToolExecutionResult result)
    {
        return offloader == null ? result : offloader.apply(result);
    }

    @FunctionalInterface
    interface BeforeInvocation
    {
        void check() throws InterruptedIOException;
    }

    private record Entry(Tool tool, ToolSpec spec)
    {
    }
}
