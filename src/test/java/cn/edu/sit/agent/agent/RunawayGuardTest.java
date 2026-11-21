package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.tool.ToolExecutionResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RunawayGuardTest {
    @Test
    void thirdStepRemindsOnceAndFifthStops() {
        RunawayGuard guard = new RunawayGuard();
        assertNull(guard.observe(List.of(ok("{}"))).reminder());
        assertNull(guard.observe(List.of(ok("{}"))).reminder());
        assertNotNull(guard.observe(List.of(ok("{}"))).reminder());
        assertNull(guard.observe(List.of(ok("{}"))).reminder());
        assertTrue(guard.observe(List.of(ok("{}"))).forceFinalization());
    }

    @Test
    void sameBatchDuplicatesCountAsOneStepAndJsonOrderDoesNotChangeAction() {
        RunawayGuard guard = new RunawayGuard();
        assertNull(guard.observe(List.of(ok("{\"b\":2,\"a\":1}"), ok("{\"a\":1,\"b\":2}"),
                ok("{\"a\":1,\"b\":2}"))).reminder());
        assertNull(guard.observe(List.of(ok("{ \"a\":1, \"b\":2 }"))).reminder());
        assertNotNull(guard.observe(List.of(ok("{\"b\":2,\"a\":1}"))).reminder());
    }

    @Test
    void absentOrChangedActionResetsStreak() {
        RunawayGuard guard = new RunawayGuard();
        guard.observe(List.of(ok("{\"a\":1}")));
        guard.observe(List.of(ok("{\"a\":1}")));
        guard.observe(List.of(ok("{\"a\":2}")));
        assertNull(guard.observe(List.of(ok("{\"a\":1}"))).reminder());
        guard.observe(List.of());
        assertNull(guard.observe(List.of(ok("{\"a\":1}"))).reminder());
    }

    @Test
    void sameErrorFamilyCountsEvenWhenArgumentsChangeAndSuccessResetsIt() {
        RunawayGuard guard = new RunawayGuard();
        for (int i = 0; i < 2; i++) {
            assertNull(guard.observe(List.of(failed(i))).reminder());
        }
        guard.observe(List.of(ok("{}")));
        assertNull(guard.observe(List.of(failed(2))).reminder());
        assertNull(guard.observe(List.of(failed(3))).reminder());
        assertNotNull(guard.observe(List.of(failed(4))).reminder());
        guard.observe(List.of(failed(5)));
        assertTrue(guard.observe(List.of(failed(6))).forceFinalization());
    }

    @Test
    void unexecutedCallsDoNotCountAndStopMustExceedReminderThreshold() {
        RunawayGuard guard = new RunawayGuard();
        guard.observe(List.of(ok("{}")));
        guard.observe(List.of(ok("{}")));
        guard.observe(List.of(new ToolExecutionResult("id", "echo", "{}", "stopped", ToolExecutionResult.Error.NOT_EXECUTED)));
        assertNull(guard.observe(List.of(ok("{}"))).reminder());
        assertThrows(IllegalArgumentException.class, () -> new RunawayGuard(3, 3));
    }

    private static ToolExecutionResult ok(String arguments) {
        return new ToolExecutionResult("id", "echo", arguments, "ok", ToolExecutionResult.Error.NONE);
    }

    private static ToolExecutionResult failed(int step) {
        return new ToolExecutionResult("id", "echo", "{\"step\":" + step + "}", "failed", ToolExecutionResult.Error.PERMISSION);
    }
}
