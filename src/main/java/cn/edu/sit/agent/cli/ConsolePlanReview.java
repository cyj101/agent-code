package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.agent.PlanExecuteAgent;
import cn.edu.sit.agent.plan.ExecutionPlan;
import cn.edu.sit.agent.plan.Task;

import java.io.PrintWriter;
import java.util.Scanner;

/**
 * Shares the REPL scanner; only the coordinator reads input or writes output.
 */
final class ConsolePlanReview implements PlanExecuteAgent.ReviewHandler, PlanExecuteAgent.Listener
{
    private final Scanner input;
    private final PrintWriter output;

    ConsolePlanReview(Scanner input, PrintWriter output)
    {
        this.input = input;
        this.output = output;
    }

    @Override
    public PlanExecuteAgent.Decision review(ExecutionPlan plan)
    {
        output.printf("📝 计划已生成（%d 个任务，%d 批）%n", plan.getAllTasks().size(), plan.getExecutionBatches().size());
        output.println("   " + plan.getSummary());
        for (Task task : plan.getAllTasks())
        {
            output.printf("   %s [%s] %s（依赖：%s）%n", task.getId(), task.getType(), task.getDescription(),
                    task.getDependencies().isEmpty() ? "无" : String.join(", ", task.getDependencies()));
        }
        output.println("   [回车执行 / 输入补充要求 / cancel]");
        output.flush();
        String feedback;
        synchronized (input)
        {
            if (!input.hasNextLine()) return PlanExecuteAgent.Decision.cancel();
            feedback = input.nextLine().strip();
        }
        if ("cancel".equalsIgnoreCase(feedback)) return PlanExecuteAgent.Decision.cancel();
        return feedback.isEmpty() ? PlanExecuteAgent.Decision.execute() : PlanExecuteAgent.Decision.revise(feedback);
    }

    @Override
    public void onNotice(String text)
    {
        output.println(text);
        output.flush();
    }

    @Override
    public void onToolProgress(Task task, String text)
    {
        output.printf("[%s] %s%n", task.getId(), text);
    }

    @Override
    public boolean onTaskOutput(Task task, String text)
    {
        output.println("[" + task.getId() + "] " + task.getDescription());
        output.println(text);
        output.println((task.getStatus() == Task.TaskStatus.COMPLETED ? "✅ " : "❌ ") + task.getId());
        output.flush();
        return true;
    }
}
