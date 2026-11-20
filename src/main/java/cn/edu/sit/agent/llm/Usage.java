package cn.edu.sit.agent.llm;

/** Provider-reported token counts; absent usage is represented by null, not zero. */
public record Usage(long inputTokens, long outputTokens) {
    public Usage {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("Token usage must not be negative");
        }
    }
}
