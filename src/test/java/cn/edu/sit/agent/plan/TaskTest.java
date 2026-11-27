package cn.edu.sit.agent.plan;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskTest {
    private Task task() { return new Task("a", "read", Task.TaskType.FILE_READ, List.of()); }
    @Test void transitionsAndRetainsCompletedResult() {
        Task task = task();
        assertThrows(IllegalStateException.class, () -> task.markCompleted("premature"));
        task.markStarted(); task.markCompleted("actual");
        assertEquals(Task.TaskStatus.COMPLETED, task.getStatus());
        assertEquals("actual", task.getResult());
        assertThrows(IllegalStateException.class, task::markStarted);
        assertThrows(IllegalStateException.class, () -> task.markSkipped("later"));
    }
    @Test void failureKeepsPartialEvidence() {
        Task task = task(); task.markStarted(); task.markFailed("timeout", "partial output");
        assertEquals(Task.TaskStatus.FAILED, task.getStatus());
        assertEquals("timeout", task.getError());
        assertEquals("partial output", task.getResult());
    }
    @Test void skippedTasksCannotStart() {
        Task task = task(); task.markSkipped("dependency failed");
        assertEquals(Task.TaskStatus.SKIPPED, task.getStatus());
        assertThrows(IllegalStateException.class, task::markStarted);
    }
    @Test void edgesAreDefensiveCopies() {
        List<String> deps = new ArrayList<>(List.of("b"));
        Task task = new Task("a", "read", Task.TaskType.FILE_READ, deps);
        deps.clear();
        assertEquals(List.of("b"), task.getDependencies());
        assertThrows(UnsupportedOperationException.class, () -> task.getDependencies().add("c"));
    }
}
