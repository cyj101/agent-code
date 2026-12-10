package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.plan.ExecutionPlan;
import cn.edu.sit.agent.plan.Task;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Set;
import java.util.regex.Pattern;

public final class TeamPlanParser
{
    static final int MAX_STEPS = 32;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public ExecutionPlan parse(String goal, String reply) throws IOException
    {
        JsonNode root = TeamStructuredReply.object(reply);
        TeamStructuredReply.fields(root, Set.of("summary", "steps"));
        String summary = TeamStructuredReply.text(root.get("summary"), 1500);
        JsonNode steps = root.path("steps");
        if (!steps.isArray() || steps.isEmpty() || steps.size() > MAX_STEPS)
        {
            throw new IOException("steps 必须包含 1–" + MAX_STEPS + " 个任务");
        }
        var tasks = new ArrayList<Task>();
        for (JsonNode step : steps)
        {
            TeamStructuredReply.fields(step, Set.of("id", "role", "description", "type", "dependencies"));
            String id = id(step.get("id"));
            if (!"WORKER".equals(TeamStructuredReply.text(step.get("role"), 16)))
            {
                throw new IOException("执行任务的角色必须是 WORKER");
            }
            String description = TeamStructuredReply.text(step.get("description"), 2000);
            String typeText = TeamStructuredReply.text(step.get("type"), 16);
            JsonNode dependencies = step.path("dependencies");
            if (!dependencies.isArray() || dependencies.size() >= MAX_STEPS)
            {
                throw new IOException("dependencies 必须是任务 ID 数组");
            }
            var ids = new ArrayList<String>();
            for (JsonNode dependency : dependencies) ids.add(id(dependency));
            try
            {
                tasks.add(new Task(id, description, Task.TaskType.valueOf(typeText), ids));
            } catch (IllegalArgumentException invalid)
            {
                throw new IOException("执行任务的 type 无效");
            }
        }
        try
        {
            return new ExecutionPlan(goal, summary, tasks);
        } catch (IllegalArgumentException invalid)
        {
            throw new IOException("团队计划校验失败：" + invalid.getMessage());
        }
    }

    private static String id(JsonNode node) throws IOException
    {
        String id = TeamStructuredReply.text(node, 64);
        if (!ID.matcher(id).matches()) throw new IOException("任务 ID 必须由字母、数字、下划线或连字符组成");
        return id;
    }
}
