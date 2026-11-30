package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Verbatim source validation is not truth validation. Output is always an unverified candidate.
 */
public final class AutoFactExtractor
{
    public static final String PROMPT = "你只抽取用户明确陈述的稳定事实。只输出 {\"facts\":[{\"quote\":\"原文连续片段\"}]}，最多3条。不选问题、否定纠正、引用、示例、临时任务或凭证；不要改写，不调用工具。";
    private static final Pattern SENSITIVE = Pattern.compile("(?i)api[_ -]?key|secret|password|passwd|bearer|token|sk-[a-z0-9]|密码|密钥|身份证|手机号|电话|邮箱|验证码");
    private static final Pattern EXCLUDED = Pattern.compile("[？?\"“”‘’`]|之前|过时|不是|不再|据说|文档说|例如|今天|这次|临时|明天|现在");
    private static final Pattern STABLE = Pattern.compile("项目|仓库|团队|偏好|习惯|默认|技术栈|长期|始终|每次|以后");
    private final LlmClient client;

    public AutoFactExtractor(LlmClient client)
    {
        this.client = Objects.requireNonNull(client);
    }

    public List<String> extract(String userOriginal) throws IOException
    {
        if (userOriginal == null || userOriginal.length() < 5 || userOriginal.length() > 4000) return List.of();
        String safe = Arrays.stream(userOriginal.split("(?<=[。；;\\n])")).filter(sentence -> !SENSITIVE.matcher(sentence).find()
                && !EXCLUDED.matcher(sentence).find() && STABLE.matcher(sentence).find()).reduce("", String::concat);
        if (safe.isBlank()) return List.of();
        ChatResponse response = client.chatOnce(List.of(Message.system(PROMPT), Message.user(safe)), List.of(), StreamSink.NO_OP);
        CancellationContext.throwIfCancelled();
        if (response.hasToolCalls() || !"stop".equals(response.finishReason())) return List.of();
        try
        {
            var root = Json.parse(response.content());
            if (!root.isObject() || root.size() != 1 || !root.path("facts").isArray() || root.path("facts").size() > 3)
                return List.of();
            Set<String> facts = new LinkedHashSet<>();
            for (var item : root.path("facts"))
            {
                if (!item.isObject() || item.size() != 1 || !item.path("quote").isTextual()) return List.of();
                String quote = item.path("quote").asText();
                if (quote.length() >= 5 && quote.length() <= 180 && !quote.contains("\n") && safe.contains(quote)
                        && userOriginal.contains(quote) && !SENSITIVE.matcher(quote).find() && !EXCLUDED.matcher(quote).find())
                    facts.add(quote);
            }
            return List.copyOf(facts);
        } catch (IOException | RuntimeException e)
        {
            return List.of();
        }
    }
}
