package cn.edu.sit.agent.agent;

/** Known token counts are a lower bound when usageComplete is false. */
public record AgentResult(Status status, String content, String reason, long iterations,
                          long knownTokens, boolean usageComplete) {
    public enum Status { COMPLETED, PARTIAL, CANCELLED, FAILED }
}
