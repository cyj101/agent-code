package cn.edu.sit.agent.plan;

import java.util.*;

/**
 * Validated DAG. The coordinator owns task state transitions.
 */
public final class ExecutionPlan
{
    private final String id = "plan_" + UUID.randomUUID();
    private final String goal;
    private final String summary;
    private final LinkedHashMap<String, Task> tasks = new LinkedHashMap<>();
    private final List<String> executionOrder;

    public ExecutionPlan(String goal, String summary, List<Task> nodes)
    {
        this.goal = Objects.requireNonNull(goal);
        this.summary = Objects.requireNonNull(summary);
        if (nodes.isEmpty() || nodes.size() > 256) throw new IllegalArgumentException("任务数必须为 1–256");
        for (Task task : nodes)
        {
            if (task.getStatus() != Task.TaskStatus.PENDING) throw new IllegalArgumentException("计划任务必须尚未执行");
            if (tasks.putIfAbsent(task.getId(), task) != null) throw new IllegalArgumentException("重复任务 id");
        }
        Map<String, List<String>> reverse = new LinkedHashMap<>();
        tasks.keySet().forEach(key -> reverse.put(key, new ArrayList<>()));
        for (Task task : nodes)
        {
            Set<String> unique = new HashSet<>();
            for (String dependency : task.getDependencies())
            {
                if (!tasks.containsKey(dependency)) throw new IllegalArgumentException("依赖必须引用已声明的任务 id");
                if (!unique.add(dependency)) throw new IllegalArgumentException("重复依赖");
                reverse.get(dependency).add(task.getId());
            }
        }
        List<String> order = new ArrayList<>();
        Map<String, Integer> colors = new HashMap<>();
        for (String key : tasks.keySet()) visit(key, colors, order);
        executionOrder = List.copyOf(order);
        nodes.forEach(task -> task.setDependents(reverse.get(task.getId())));
    }

    private void visit(String key, Map<String, Integer> colors, List<String> order)
    {
        int color = colors.getOrDefault(key, 0);
        if (color == 1) throw new IllegalArgumentException("计划中存在循环依赖");
        if (color == 2) return;
        colors.put(key, 1);
        for (String dep : tasks.get(key).getDependencies()) visit(dep, colors, order);
        colors.put(key, 2);
        order.add(key);
    }

    public String getId()
    {
        return id;
    }

    public String getGoal()
    {
        return goal;
    }

    public String getSummary()
    {
        return summary;
    }

    public Task getTask(String key)
    {
        return tasks.get(key);
    }

    public List<Task> getAllTasks()
    {
        return List.copyOf(tasks.values());
    }

    public List<String> getExecutionOrder()
    {
        return executionOrder;
    }

    public List<Task> getExecutableTasks()
    {
        return tasks.values().stream().filter(task -> task.getStatus() == Task.TaskStatus.PENDING
                && task.getDependencies().stream().allMatch(dep -> tasks.get(dep).getStatus() == Task.TaskStatus.COMPLETED)).toList();
    }

    public double getProgress()
    {
        return tasks.values().stream().filter(task -> task.getStatus() == Task.TaskStatus.COMPLETED).count() / (double) tasks.size();
    }

    public List<List<Task>> getExecutionBatches()
    {
        Set<String> done = new HashSet<>();
        List<List<Task>> batches = new ArrayList<>();
        while (done.size() < tasks.size())
        {
            List<Task> batch = tasks.values().stream().filter(task -> !done.contains(task.getId())
                    && done.containsAll(task.getDependencies())).toList();
            batches.add(batch);
            batch.forEach(task -> done.add(task.getId()));
        }
        return List.copyOf(batches);
    }

    public List<Task> skipDependentsOf(String failedId)
    {
        List<Task> skipped = new ArrayList<>();
        Deque<String> queue = new ArrayDeque<>(List.of(failedId));
        Set<String> visited = new HashSet<>();
        while (!queue.isEmpty())
        {
            Task current = tasks.get(queue.remove());
            for (String key : current.getDependents())
            {
                if (!visited.add(key)) continue;
                Task task = tasks.get(key);
                if (task.getStatus() == Task.TaskStatus.PENDING)
                {
                    task.markSkipped("依赖任务 " + failedId + " 失败");
                    skipped.add(task);
                }
                queue.add(key);
            }
        }
        return List.copyOf(skipped);
    }

    public void skipAllPending(String reason)
    {
        tasks.values().stream().filter(task -> task.getStatus() == Task.TaskStatus.PENDING)
                .forEach(task -> task.markSkipped(reason));
    }
}
