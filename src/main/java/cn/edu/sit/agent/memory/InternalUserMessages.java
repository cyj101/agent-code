package cn.edu.sit.agent.memory;

/**
 * Origin is recorded separately: a human typing these prefixes remains a real user.
 */
public final class InternalUserMessages
{
    public static final String SKILL_INJECTION_MARKER = "[PAICLI_SKILL_INJECTION]";
    public static final String RUNAWAY_REMINDER_PREFIX = "[runaway guard]";

    private InternalUserMessages()
    {
    }

    public static String mark(String text)
    {
        return RUNAWAY_REMINDER_PREFIX + " " + text;
    }

    public static boolean isInternal(ConversationHistory.Item item)
    {
        return item.origin() == ConversationHistory.Origin.INTERNAL;
    }
}
