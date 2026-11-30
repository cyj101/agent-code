package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.Message;
import cn.edu.sit.agent.tool.ToolResultBoundary;
import cn.edu.sit.agent.tool.ToolExecutionResult;
import cn.edu.sit.agent.util.Json;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Changes only old bodies. Never drops protocol messages or recommends rerunning writes.
 */
public final class ToolResultClearer
{
    private static final Pattern OFFLOAD = Pattern.compile("\\.agent/tool-outputs/[^\\s\"\\\\]+(?:/[^\\s\"\\\\]+)*");

    public int clear(ConversationHistory history)
    {
        List<ConversationHistory.Item> items = new ArrayList<>(history.items());
        List<Integer> tools = new ArrayList<>();
        for (int i = 0; i < items.size(); i++)
            if (items.get(i).origin() == ConversationHistory.Origin.TOOL) tools.add(i);
        int changed = 0;
        for (int n = 0; n < tools.size() - 3; n++)
        {
            int index = tools.get(n);
            Message old = items.get(index).message();
            String content = old.content();
            if (content == null || content.length() < 400 || content.contains("[已清理的旧工具结果]")) continue;
            // Keep known failures as execution evidence instead of losing their diagnostics.
            if (content.contains("\"successful\":false")) continue;
            var path = OFFLOAD.matcher(content);
            String placeholder = "[已清理的旧工具结果] 调用 " + old.toolCallId() + "，原输出 " + content.length() + " 字符。"
                    + (path.find() ? "已有转存文件：" + path.group() + "。" : "原始输出可查会话记录。")
                    + "旧结果可能过时；不要为恢复上下文重放有副作用的操作。";
            String wrapped = ToolResultBoundary.wrap("cleared", placeholder);
            try
            {
                var data = Json.parse(content.substring(content.indexOf('\n') + 1, content.lastIndexOf("\n</tool_result>")));
                if (data.isObject() && data.path("tool").isTextual() && data.path("error").isTextual())
                {
                    wrapped = ToolResultBoundary.wrap(new ToolExecutionResult(old.toolCallId(), data.path("tool").asText(), "{}", placeholder,
                            ToolExecutionResult.Error.valueOf(data.path("error").asText())));
                }
            } catch (Exception ignored)
            { /* Keep generic fixture bodies bounded without inventing status. */ }
            items.set(index, new ConversationHistory.Item(Message.tool(old.toolCallId(), wrapped), ConversationHistory.Origin.TOOL));
            changed++;
        }
        if (changed > 0) history.replace(items);
        return changed;
    }
}
