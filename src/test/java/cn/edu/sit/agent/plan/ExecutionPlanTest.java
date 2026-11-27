package cn.edu.sit.agent.plan;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ExecutionPlanTest {
    private Task task(String id, String... deps) { return new Task(id, id, Task.TaskType.ANALYSIS, List.of(deps)); }
    private ExecutionPlan plan(Task... tasks) { return new ExecutionPlan("goal", "summary", List.of(tasks)); }
    @Test void forwardReferencesHaveDependencyFirstTopologyAndReverseEdges() {
        ExecutionPlan plan = plan(task("c", "a", "b"), task("a"), task("b", "a"));
        assertEquals(List.of("a", "b", "c"), plan.getExecutionOrder());
        assertEquals(List.of("c", "b"), plan.getTask("a").getDependents());
        assertEquals(List.of("c", "a", "b"), plan.getAllTasks().stream().map(Task::getId).toList());
    }
    @Test void rejectsCyclesSelfCyclesAndUnknownEdges() {
        assertThrows(IllegalArgumentException.class, () -> plan(task("a", "b"), task("b", "a")));
        assertThrows(IllegalArgumentException.class, () -> plan(task("a", "a")));
        assertThrows(IllegalArgumentException.class, () -> plan(task("a", "unknown")));
    }
    @Test void rejectsDuplicateNodesEdgesAndEmptyPlans() {
        assertThrows(IllegalArgumentException.class, () -> plan(task("a"), task("a")));
        assertThrows(IllegalArgumentException.class, () -> plan(task("a"), task("b", "a", "a")));
        assertThrows(IllegalArgumentException.class, () -> plan());
    }
    @Test void readyTasksWaitForCompletedDependenciesAndIgnoreRunningTasks() {
        ExecutionPlan plan = plan(task("a"), task("b"), task("c", "a", "b"));
        assertEquals(List.of("a", "b"), plan.getExecutableTasks().stream().map(Task::getId).toList());
        plan.getTask("a").markStarted(); plan.getTask("a").markCompleted("A");
        plan.getTask("b").markStarted();
        assertTrue(plan.getExecutableTasks().isEmpty());
        plan.getTask("b").markCompleted("B");
        assertEquals(List.of("c"), plan.getExecutableTasks().stream().map(Task::getId).toList());
    }
    @Test void batchesFollowDagLayers() {
        ExecutionPlan plan = plan(task("a"), task("b"), task("c", "a"), task("d", "b", "c"));
        assertEquals(List.of(List.of("a", "b"), List.of("c"), List.of("d")),
                plan.getExecutionBatches().stream().map(batch -> batch.stream().map(Task::getId).toList()).toList());
    }
    @Test void skipsTransitiveDependentsAndPreservesIndependentBranch() {
        ExecutionPlan plan = plan(task("a"), task("b", "a"), task("c", "b"), task("d"));
        plan.getTask("a").markStarted(); plan.getTask("a").markFailed("failure");
        assertEquals(2, plan.skipDependentsOf("a").size());
        assertEquals(Task.TaskStatus.SKIPPED, plan.getTask("c").getStatus());
        assertEquals(List.of("d"), plan.getExecutableTasks().stream().map(Task::getId).toList());
        assertTrue(plan.skipDependentsOf("a").isEmpty());
    }
    @Test void progressCountsOnlyCompletedNodes() {
        ExecutionPlan plan = plan(task("a"), task("b"), task("c"), task("d"));
        plan.getTask("a").markStarted(); plan.getTask("a").markCompleted("A");
        plan.getTask("b").markStarted(); plan.getTask("b").markFailed("B");
        plan.getTask("c").markSkipped("C");
        assertEquals(0.25, plan.getProgress());
    }
}
