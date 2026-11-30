package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.Message;
import cn.edu.sit.agent.llm.ToolSpec;

import java.util.List;

/**
 * Request-size estimate, independent of cumulative AgentBudget usage.
 */
public record TokenBudget(int window, int summaryReserve, int safetyMargin)
{
    public TokenBudget
    {
        if (window < 128 || summaryReserve < 0 || safetyMargin < 0
                || (long) summaryReserve + safetyMargin >= window)
            throw new IllegalArgumentException("上下文预算配置无效");
    }

    public static TokenBudget defaults()
    {
        return new TokenBudget(Integer.getInteger("agent.context.window", 128000),
                Integer.getInteger("agent.context.summary.reserve", 8000), Integer.getInteger("agent.context.safety", 4000));
    }

    public static int estimate(String text)
    {
        if (text == null || text.isEmpty()) return 0;
        long chinese = text.codePoints().filter(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN).count();
        long other = text.codePointCount(0, text.length()) - chinese;
        return (int) Math.min(Integer.MAX_VALUE, Math.ceil(chinese / 1.5 + other / 4.0));
    }

    public static int estimate(List<Message> messages, List<ToolSpec> tools)
    {
        long total = 0;
        for (Message message : messages)
        {
            total += 4L + estimate(message.content()) + estimate(message.reasoningContent()) + estimate(message.toolCallId());
            for (var call : message.toolCalls())
                total += estimate(call.id()) + estimate(call.name()) + estimate(call.arguments());
        }
        for (ToolSpec tool : tools)
        {
            total += estimate(tool.name()) + estimate(tool.description()) + estimate(tool.parameters().toString()) + 4L;
        }
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    public int summaryThreshold()
    {
        return window - summaryReserve - safetyMargin;
    }

    public int clearThreshold()
    {
        return Math.max(1, Math.min(100000, (int) (summaryThreshold() * 0.6)));
    }
}
