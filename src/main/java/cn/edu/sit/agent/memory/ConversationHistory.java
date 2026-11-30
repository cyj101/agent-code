package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.*;

import java.util.*;

/**
 * One owner per session. Origin survives checkpoints and cannot be inferred from message text.
 */
public final class ConversationHistory
{
    public enum Origin
    {SYSTEM, USER, ASSISTANT, TOOL, INTERNAL, SUMMARY, EVIDENCE}

    public record Item(Message message, Origin origin)
    {
        public Item
        {
            Objects.requireNonNull(message);
            Objects.requireNonNull(origin);
        }
    }

    private final List<Item> items = new ArrayList<>();

    public void add(Message message, Origin origin)
    {
        items.add(new Item(message, origin));
    }

    public List<Item> items()
    {
        return List.copyOf(items);
    }

    public List<Message> messages()
    {
        return items.stream().map(Item::message).toList();
    }

    public void removeInternal()
    {
        items.removeIf(InternalUserMessages::isInternal);
    }

    public void replace(List<Item> replacement)
    {
        validate(replacement);
        items.clear();
        items.addAll(replacement);
    }

    public static void validate(List<Item> entries)
    {
        Set<String> pending = new HashSet<>();
        for (int i = 0; i < entries.size(); i++)
        {
            Item item = entries.get(i);
            String expected = switch (item.origin())
            {
                case SYSTEM -> "system";
                case USER, INTERNAL -> "user";
                case TOOL -> "tool";
                case ASSISTANT, SUMMARY, EVIDENCE -> "assistant";
            };
            Message message = item.message();
            if (!expected.equals(message.role()) || item.origin() == Origin.SYSTEM && i != 0)
                throw new IllegalArgumentException("消息来源与角色不一致");
            if ("tool".equals(message.role()))
            {
                if (!pending.remove(message.toolCallId())) throw new IllegalArgumentException("工具回复没有配对调用");
            } else
            {
                if (!pending.isEmpty()) throw new IllegalArgumentException("存在未完成的工具调用");
                for (ToolCall call : message.toolCalls())
                {
                    if (!"assistant".equals(message.role()) || !pending.add(call.id()))
                        throw new IllegalArgumentException("重复或非法工具调用");
                }
            }
        }
        if (!pending.isEmpty()) throw new IllegalArgumentException("存在未完成的工具调用");
    }
}
