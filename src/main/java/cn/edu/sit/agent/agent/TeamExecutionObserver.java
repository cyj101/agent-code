package cn.edu.sit.agent.agent;

/**
 * Progress for one team run. Calls are serialized even when roles run concurrently.
 */
@FunctionalInterface
public interface TeamExecutionObserver
{
    TeamExecutionObserver NO_OP = event ->
    {
    };

    void onEvent(Event event);

    enum Kind
    {
        PLAN_READY, WORKER_STARTED, WORKER_REPORTED, REVIEW_STARTED, REVIEW_APPROVED,
        REWORK, TASK_FAILED, TASK_SKIPPED, TOOL_PROGRESS
    }

    record Event(Kind kind, String taskId, int attempt, String detail)
    {
    }
}
