package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.llm.Usage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AgentBudgetTest {
    @Test
    void defaultLimitsHaveNoIterationWallAndUnknownUsageDoesNotInventZero() {
        AgentBudget budget = new AgentBudget(AgentBudget.Limits.unlimited());
        for (int i = 0; i < 1000; i++) { budget.beginIteration(); }
        budget.recordUsage(null);
        assertEquals(AgentBudget.ExitReason.NONE, budget.check());
        assertFalse(budget.usageComplete());
        assertEquals(1000, budget.iterations());
    }

    @Test
    void explicitIterationLimitTriggersAtBoundary() {
        AgentBudget budget = new AgentBudget(new AgentBudget.Limits(0, 2));
        budget.beginIteration();
        assertEquals(AgentBudget.ExitReason.NONE, budget.check());
        budget.beginIteration();
        assertEquals(AgentBudget.ExitReason.ITERATION_LIMIT, budget.check());
    }

    @Test
    void sumsInputAndOutputAcrossRequestsAndSaturatesInsteadOfOverflowing() {
        AgentBudget budget = new AgentBudget(new AgentBudget.Limits(Long.MAX_VALUE, 0));
        budget.recordUsage(new Usage(3, 7));
        assertEquals(10, budget.knownTokens());
        budget.recordUsage(new Usage(Long.MAX_VALUE, 1));
        assertEquals(Long.MAX_VALUE, budget.knownTokens());
        assertEquals(AgentBudget.ExitReason.TOKEN_LIMIT, budget.check());
    }

    @Test
    void missingUsageFailsClosedOnlyForExplicitTokenBudget() {
        AgentBudget budget = new AgentBudget(new AgentBudget.Limits(100, 0));
        budget.recordUsage(new Usage(1, 2));
        budget.recordUsage(null);
        assertEquals(AgentBudget.ExitReason.USAGE_UNKNOWN, budget.check());
        assertEquals(3, budget.knownTokens());
    }

    @Test
    void invalidLimitsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AgentBudget.Limits(-1, 0));
    }
}
