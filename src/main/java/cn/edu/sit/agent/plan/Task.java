package cn.edu.sit.agent.plan;

import java.util.List;
import java.util.Objects;

/**
 * One node; graph edges are fixed before execution.
 */
public final class Task
{
    public enum TaskType
    {FILE_READ, FILE_WRITE, COMMAND, ANALYSIS, VERIFICATION}

    public enum TaskStatus
    {PENDING, RUNNING, COMPLETED, FAILED, SKIPPED}

    private final String id;
    private final String description;
    private final TaskType type;
    private final List<String> dependencies;
    private List<String> dependents = List.of();
    private volatile TaskStatus status = TaskStatus.PENDING;
    private volatile String result = "";
    private volatile String error = "";

    public Task(String id, String description, TaskType type, List<String> dependencies)
    {
        if (id == null || id.isBlank() || description == null || description.isBlank())
        {
            throw new IllegalArgumentException("任务 id 和 description 不能为空");
        }
        this.id = id;
        this.description = description;
        this.type = Objects.requireNonNull(type);
        this.dependencies = List.copyOf(dependencies);
    }

    public String getId()
    {
        return id;
    }

    public String getDescription()
    {
        return description;
    }

    public TaskType getType()
    {
        return type;
    }

    public List<String> getDependencies()
    {
        return dependencies;
    }

    public List<String> getDependents()
    {
        return dependents;
    }

    public TaskStatus getStatus()
    {
        return status;
    }

    public String getResult()
    {
        return result;
    }

    public String getError()
    {
        return error;
    }

    void setDependents(List<String> ids)
    {
        dependents = List.copyOf(ids);
    }

    public synchronized void markStarted()
    {
        require(TaskStatus.PENDING);
        status = TaskStatus.RUNNING;
    }

    public synchronized void markCompleted(String value)
    {
        require(TaskStatus.RUNNING);
        result = Objects.requireNonNull(value);
        status = TaskStatus.COMPLETED;
    }

    public synchronized void markFailed(String reason)
    {
        markFailed(reason, "");
    }

    public synchronized void markFailed(String reason, String partialResult)
    {
        require(TaskStatus.RUNNING);
        error = Objects.requireNonNull(reason);
        result = Objects.requireNonNull(partialResult);
        status = TaskStatus.FAILED;
    }

    public synchronized void markSkipped(String reason)
    {
        require(TaskStatus.PENDING);
        error = Objects.requireNonNull(reason);
        status = TaskStatus.SKIPPED;
    }

    private void require(TaskStatus expected)
    {
        if (status != expected) throw new IllegalStateException("非法任务状态转换: " + status);
    }
}
