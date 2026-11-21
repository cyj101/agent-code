package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.config.ConfigException;
import cn.edu.sit.agent.llm.Usage;

/** Per-run soft budget, checked between model requests. Zero limits mean unlimited. */
public final class AgentBudget {
    private final Limits limits;
    private long iterations;
    private long knownTokens;
    private boolean usageComplete = true;

    public AgentBudget(Limits limits) {
        this.limits = java.util.Objects.requireNonNull(limits);
    }

    public void beginIteration() { iterations = add(iterations, 1); }

    public void recordUsage(Usage usage) {
        if (usage == null) {
            usageComplete = false;
        } else {
            knownTokens = add(knownTokens, add(usage.inputTokens(), usage.outputTokens()));
        }
    }

    public ExitReason check() {
        if (limits.tokenBudget() > 0 && knownTokens >= limits.tokenBudget()) {
            return ExitReason.TOKEN_LIMIT;
        }
        if (limits.tokenBudget() > 0 && !usageComplete) {
            return ExitReason.USAGE_UNKNOWN;
        }
        if (limits.maxIterations() > 0 && iterations >= limits.maxIterations()) {
            return ExitReason.ITERATION_LIMIT;
        }
        return ExitReason.NONE;
    }

    public long iterations() { return iterations; }

    public long knownTokens() { return knownTokens; }

    public boolean usageComplete() { return usageComplete; }

    private static long add(long first, long second) {
        return first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second;
    }

    public enum ExitReason {
        NONE("未触发预算"), TOKEN_LIMIT("已达到 Token 预算"),
        USAGE_UNKNOWN("Token 用量未知，无法继续核算预算"), ITERATION_LIMIT("已达到显式迭代预算");

        private final String description;

        ExitReason(String description) { this.description = description; }

        public String description() { return description; }
    }

    public record Limits(long tokenBudget, long maxIterations) {
        public Limits {
            if (tokenBudget < 0 || maxIterations < 0) {
                throw new IllegalArgumentException("Budget limits must not be negative");
            }
        }

        public static Limits unlimited() { return new Limits(0, 0); }

        public static Limits fromSystemProperties() {
            return new Limits(read("agent.react.token.budget"), read("agent.react.hard.max.iterations"));
        }

        private static long read(String name) {
            String value = System.getProperty(name);
            if (value == null || value.isBlank()) {
                return 0;
            }
            try {
                long limit = Long.parseLong(value);
                if (limit >= 0) {
                    return limit;
                }
            } catch (NumberFormatException ignored) {
            }
            throw new ConfigException(name + " 必须为非负整数，0 表示不限制");
        }
    }
}
