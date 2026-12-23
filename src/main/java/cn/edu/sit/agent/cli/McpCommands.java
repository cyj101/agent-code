package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.mcp.McpServerManager;
import cn.edu.sit.agent.mcp.config.McpConfigLoader.Definition;

import java.io.PrintWriter;
import java.util.Scanner;

final class McpCommands
{
    private McpCommands()
    {
    }

    static boolean approve(Definition definition, Scanner input, PrintWriter output)
    {
        synchronized (input)
        {
            output.printf("项目 MCP 服务 %s（%s）请求启动。%n", definition.name(), definition.config().type());
            output.println("  " + definition.config().approvalPreview());
            output.print("允许该服务在本次 REPL 会话启动？[y/N] ");
            output.flush();
            return input.hasNextLine() && input.nextLine().strip().equalsIgnoreCase("y");
        }
    }

    static void execute(String[] parts, McpServerManager manager, PrintWriter output)
    {
        try
        {
            if (parts.length == 1)
            {
                var statuses = manager.statuses();
                if (statuses.isEmpty()) output.println("暂无 MCP 服务。可在 .agent/mcp.json 中配置。");
                for (var status : statuses)
                    output.printf("  %-12s %-6s %s（%d 个工具）%s%n",
                            status.name(), status.transport(), status.state(), status.tools(),
                            status.detail().isEmpty() ? "" : " · " + status.detail());
            } else if (parts.length == 3 && "logs".equals(parts[1]))
            {
                var logs = manager.logs(parts[2]);
                if (logs.isEmpty()) output.println("该 MCP 服务暂无诊断记录。");
                logs.forEach(line -> output.println("  " + line));
            } else if (parts.length == 3 && "restart".equals(parts[1]))
            {
                if (manager.restart(parts[2])) output.println("已重启 MCP 服务 " + parts[2] + "。");
                else output.println("MCP 服务未连接，可用 /mcp 或 /mcp logs 查看原因。");
            } else output.println("用法：/mcp、/mcp logs <name> 或 /mcp restart <name>");
        } catch (IllegalArgumentException invalid)
        {
            output.println(invalid.getMessage());
        }
    }
}
