package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.hitl.ApprovalPolicy;
import cn.edu.sit.agent.hitl.HitlToolRegistry;
import cn.edu.sit.agent.policy.AuditLog;
import cn.edu.sit.agent.policy.PolicyException;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.Locale;

final class PolicyCommands
{
    private PolicyCommands()
    {
    }

    static void policy(String[] args, HitlToolRegistry hitl, PrintWriter output)
    {
        if (args.length == 2)
        {
            try
            {
                hitl.setPolicy(ApprovalPolicy.valueOf(args[1].toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException invalid)
            {
                output.println("用法 /policy [auto|plan|ask]");
                return;
            }
        } else if (args.length != 1)
        {
            output.println("用法 /policy [auto|plan|ask]");
            return;
        }
        String description = switch (hitl.policy())
        {
            case AUTO -> "简单的低风险 Shell 调用按规则执行，中危写操作逐次确认";
            case PLAN -> "先审阅计划，再逐次确认中高危工具调用";
            case ASK -> "中高危工具逐次确认";
        };
        output.printf("当前策略 %s · %s%n", hitl.policy().name().toLowerCase(Locale.ROOT), description);
    }

    static void audit(String[] args, AuditLog audit, PrintWriter output)
    {
        int limit = 10;
        try
        {
            if (args.length > 2) throw new NumberFormatException();
            if (args.length == 2) limit = Integer.parseInt(args[1]);
            if (limit < 1 || limit > 200) throw new NumberFormatException();
        } catch (NumberFormatException invalid)
        {
            output.println("用法 /audit [1–200]");
            return;
        }
        if (audit == null)
        {
            output.println("本会话未配置审计目录。");
            return;
        }
        try
        {
            var entries = audit.recent(limit);
            if (entries.isEmpty()) output.println("暂无危险操作审计记录。");
            for (var row : entries)
            {
                output.printf("%s %s %s → %s (%s) [%s %s]%n", row.timestamp(), row.tool(), row.arguments(),
                        row.outcome(), row.approver(), row.stage(), row.detail());
            }
        } catch (IOException | PolicyException failure)
        {
            output.println("无法读取审计记录，请检查审计目录。");
        }
    }
}
