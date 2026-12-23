package cn.edu.sit.agent.hitl;

import java.util.regex.Pattern;

public enum ApprovalPolicy
{
    AUTO, PLAN, ASK;

    public enum Risk
    {LOW, MEDIUM, HIGH}

    private static final Pattern LOW_RISK_COMMAND =
            Pattern.compile("(?i)(?:pwd|cd|ver|echo [a-z0-9 _.\\-]{1,80})");

    public static Risk risk(String tool)
    {
        if (tool.startsWith("mcp__")) return Risk.MEDIUM;
        return switch (tool)
        {
            case "execute_command" -> Risk.HIGH;
            case "write_file", "edit_file", "create_project" -> Risk.MEDIUM;
            default -> Risk.LOW;
        };
    }

    public boolean autoAllowsCommand(String command)
    {
        return this == AUTO && LOW_RISK_COMMAND.matcher(command.strip()).matches();
    }
}
