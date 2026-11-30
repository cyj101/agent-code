package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.history.ConversationLedger;
import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * Session-local history; shared durable storage and ledger may be used by independent DAG sessions.
 */
public final class MemoryManager
{
    private final ConversationHistory history = new ConversationHistory();
    private final LlmClient client;
    private final AutoCompactionManager compaction;
    private final TokenBudget budget;
    private final LongTermMemory longTerm;
    private final ConversationLedger ledger;
    private final String project;
    private final String actor;
    private String baseSystem = "";
    private String context = "";
    private String notice = "";
    private boolean ledgerFailed;

    public MemoryManager(LlmClient client)
    {
        this(client, TokenBudget.defaults(), null, null, "", "main");
    }

    public MemoryManager(LlmClient client, TokenBudget budget, LongTermMemory longTerm, ConversationLedger ledger, String project, String actor)
    {
        this.client = client;
        this.budget = budget;
        this.longTerm = longTerm;
        this.ledger = ledger;
        this.project = project;
        this.actor = actor;
        compaction = new AutoCompactionManager(client);
    }

    public static MemoryManager persistent(LlmClient client, Path root, Path projectRoot) throws IOException
    {
        StoragePaths paths = new StoragePaths(root);
        String project = projectRoot.toRealPath().toString();
        return new MemoryManager(client, TokenBudget.defaults(), new LongTermMemory(paths), new ConversationLedger(paths, project), project, "main");
    }

    public MemoryManager fork(LlmClient model, String taskActor)
    {
        return new MemoryManager(model, budget, longTerm, ledger, project, taskActor);
    }

    public void initialize(String system)
    {
        if (!history.items().isEmpty()) throw new IllegalStateException("会话已初始化");
        baseSystem = system;
        add(Message.system(system), ConversationHistory.Origin.SYSTEM);
    }

    public void add(Message message, ConversationHistory.Origin origin)
    {
        history.add(message, origin);
        if (ledger != null && !ledgerFailed) try
        {
            ledger.message(actor, new ConversationHistory.Item(message, origin));
        } catch (IOException | RuntimeException e)
        {
            ledgerFailed = true;
            notice = "会话记录写入失败，当前对话继续，但不能保证恢复。";
        }
    }

    public List<Message> messages()
    {
        return history.messages();
    }

    public List<Usage> drainUsage()
    {
        return compaction.drainUsage();
    }

    public void endRun()
    {
        history.removeInternal();
        checkpoint("view_checkpoint");
    }

    public void beginQuery(String query)
    {
        context = "";
        if (longTerm != null) try
        {
            context = new MemoryRetriever(longTerm).context(query, project, Math.min(2048, budget.summaryThreshold() / 8));
        } catch (IOException | RuntimeException e)
        {
            notice = "长期记忆不可用，本轮未注入记忆。";
        }
    }

    private List<Message> requestView()
    {
        List<Message> view = new ArrayList<>(history.messages());
        // Only explicit user-saved facts are included; candidates cannot become system instructions.
        if (!view.isEmpty()) view.set(0, Message.system(baseSystem + (context.isEmpty() ? "" : "\n\n" + context)));
        return List.copyOf(view);
    }

    public List<Message> prepare(List<cn.edu.sit.agent.llm.ToolSpec> tools) throws IOException
    {
        ConversationHistory.validate(history.items());
        int overhead = Math.max(0, TokenBudget.estimate(requestView(), tools) - TokenBudget.estimate(history.messages(), tools));
        var result = compaction.compact(history, budget, tools, false, overhead);
        if (result.cleared() > 0 || result.summarized())
        {
            checkpoint("view_checkpoint");
            notice = "上下文已压缩：" + result.before() + " → " + result.after() + " token。";
        } else if (!result.notice().isEmpty()) notice = result.notice();
        List<Message> view = requestView();
        if (TokenBudget.estimate(view, tools) > budget.summaryThreshold())
            throw new IOException("上下文不足，无法安全缩短；请拆分任务或调整窗口配置。");
        return view;
    }

    public AutoCompactionManager.Result compact(List<cn.edu.sit.agent.llm.ToolSpec> tools) throws IOException
    {
        var result = compaction.compact(history, budget, tools, true, TokenBudget.estimate(context));
        if (result.summarized()) checkpoint("view_checkpoint");
        return result;
    }

    public void clear()
    {
        history.replace(List.of(new ConversationHistory.Item(Message.system(baseSystem), ConversationHistory.Origin.SYSTEM)));
        context = "";
        checkpoint("history_clear");
    }

    public String report(List<cn.edu.sit.agent.llm.ToolSpec> tools)
    {
        return "估算已用 " + TokenBudget.estimate(requestView(), tools) + " / " + budget.window() + " token（清理阈值 "
                + budget.clearThreshold() + "，摘要阈值 " + budget.summaryThreshold() + "）；累计调用预算另行统计。";
    }

    public LongTermMemory.WriteResult save(String text, String scope) throws IOException
    {
        requireStorage();
        return longTerm.save(MemoryEntry.fact(text, scope, project, false));
    }

    public List<MemoryEntry> memories() throws IOException
    {
        requireStorage();
        return longTerm.all(project);
    }

    public LongTermMemory.WriteResult confirm(String id) throws IOException
    {
        MemoryEntry entry = memories().stream().filter(item -> item.id().equals(id) && item.candidate()).findFirst()
                .orElseThrow(() -> new IOException("没有当前项目可确认的候选记忆"));
        return longTerm.save(MemoryEntry.fact(entry.content(), entry.scope(), entry.project(), false));
    }

    public int extractCandidates(String original) throws IOException
    {
        if (!Boolean.getBoolean("agent.memory.auto.extract") || longTerm == null) return 0;
        int saved = 0;
        for (String fact : new AutoFactExtractor(client).extract(original))
        {
            CancellationContext.throwIfCancelled();
            if (longTerm.save(MemoryEntry.fact(fact, "project", project, true)).status() == LongTermMemory.Status.STORED)
                saved++;
        }
        return saved;
    }

    public List<String> sessions() throws IOException
    {
        if (ledger == null) throw new IOException("会话持久化未启用");
        return ledger.sessions();
    }

    public ConversationLedger.Restored resume(String id) throws IOException
    {
        if (ledger == null) throw new IOException("会话持久化未启用");
        var restored = ledger.restore(id, "main");
        List<ConversationHistory.Item> replacement = new ArrayList<>();
        replacement.add(new ConversationHistory.Item(Message.system(baseSystem), ConversationHistory.Origin.SYSTEM));
        replacement.addAll(restored.view());
        history.replace(replacement);
        context = "";
        checkpoint("view_checkpoint");
        return restored;
    }

    public String sessionId()
    {
        return ledger == null ? "未持久化" : ledger.sessionId();
    }

    public String drainNotice()
    {
        String value = notice;
        notice = "";
        return value;
    }

    private void checkpoint(String event)
    {
        if (ledger != null && !ledgerFailed) try
        {
            ledger.event(actor, event, history.items());
        } catch (IOException | RuntimeException e)
        {
            ledgerFailed = true;
            notice = "会话检查点写入失败，不能保证恢复。";
        }
    }

    private void requireStorage() throws IOException
    {
        if (longTerm == null) throw new IOException("长期记忆未启用");
    }
}
