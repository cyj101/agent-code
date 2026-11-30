package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TokenBudgetTest {
    @Test void estimatesMixedChineseAsciiAndMessageOverhead() {
        assertEquals(0, TokenBudget.estimate((String) null)); assertEquals(0, TokenBudget.estimate(""));
        assertEquals(2, TokenBudget.estimate("中文")); assertEquals(1, TokenBudget.estimate("abcd"));
        assertEquals(2, TokenBudget.estimate("中文ab"));
        assertEquals(11, TokenBudget.estimate(List.of(Message.user("中文"), Message.assistant("abcd")), List.of()));
    }
    @Test void includesThinkingArgumentsIdsAndSchemas() {
        Message message = new Message("assistant", "", List.of(new ToolCall("id", "read_file", "x".repeat(100))), null, "思考".repeat(20), List.of());
        ToolSpec tool = new ToolSpec("read_file", "description", Json.parseUnchecked("{\"type\":\"object\"}"));
        int basic = TokenBudget.estimate(List.of(Message.assistant("")), List.of());
        assertTrue(TokenBudget.estimate(List.of(message), List.of()) > basic + 25);
        assertTrue(TokenBudget.estimate(List.of(message), List.of(tool)) > TokenBudget.estimate(List.of(message), List.of()));
    }
    @Test void derivesThresholdsAndRejectsInvalidBudgets() {
        TokenBudget budget = new TokenBudget(100000, 4000, 1000);
        assertEquals(95000, budget.summaryThreshold()); assertEquals(57000, budget.clearThreshold());
        assertTrue(new TokenBudget(1000000, 1000, 1000).clearThreshold() <= 100000);
        assertThrows(IllegalArgumentException.class, () -> new TokenBudget(1000, 900, 100));
        assertThrows(IllegalArgumentException.class, () -> new TokenBudget(1000, -1, 100));
    }
}
