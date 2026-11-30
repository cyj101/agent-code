package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.*;

import java.io.IOException;
import java.util.List;

/**
 * Offload already happens at tool ingestion; clearing precedes model summarization.
 */
public final class AutoCompactionManager
{
    public record Result(int cleared, boolean summarized, int before, int after, String notice)
    {
    }

    private final ConversationHistoryCompactor compactor;
    private final ToolResultClearer clearer = new ToolResultClearer();

    public AutoCompactionManager(LlmClient client)
    {
        compactor = new ConversationHistoryCompactor(client);
    }

    public List<Usage> drainUsage()
    {
        return compactor.drainUsage();
    }

    public Result compact(ConversationHistory history, TokenBudget budget, List<ToolSpec> tools, boolean force, int externalTokens) throws IOException
    {
        int before = TokenBudget.estimate(history.messages(), tools) + externalTokens;
        int cleared = !force && before >= budget.clearThreshold() ? clearer.clear(history) : 0;
        int current = TokenBudget.estimate(history.messages(), tools) + externalTokens;
        boolean summarized = false;
        String notice = "";
        if (force || current >= budget.summaryThreshold())
        {
            try
            {
                summarized = compactor.compact(history, force ? 1 : 3, Math.max(128, budget.summaryThreshold() - externalTokens - 1024));
            } catch (IOException e)
            {
                cn.edu.sit.agent.runtime.CancellationContext.throwIfCancelled();
                notice = "摘要请求失败，保留摘要前的上下文。";
            }
            if (!summarized && notice.isEmpty()) notice = "没有可安全缩短的历史，保留原上下文。";
        }
        return new Result(cleared, summarized, before, TokenBudget.estimate(history.messages(), tools) + externalTokens, notice);
    }
}
