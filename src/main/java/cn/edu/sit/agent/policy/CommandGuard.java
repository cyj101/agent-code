package cn.edu.sit.agent.policy;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Fast rejection of obvious destructive commands, not a shell parser or OS sandbox.
 */
public final class CommandGuard
{
    private static final List<Pattern> DENY = List.of(
            Pattern.compile("(?is)\\b(sudo|mkfs|diskpart|format-volume|format\\.com|shutdown|reboot|halt|poweroff)\\b"),
            Pattern.compile("(?is)\\bformat\\s+[a-z]:"),
            Pattern.compile("(?is)\\bdd\\b.*\\bof\\s*=\\s*/dev/"),
            Pattern.compile("(?is)\\brm\\b[^;&|]*(?:\\s[\"']?/|~|\\$\\{?home|%userprofile%|\\.\\.[/\\\\])"),
            Pattern.compile("(?is)\\b(curl|wget|invoke-webrequest|iwr)\\b.*\\|\\s*(sh|bash|zsh|powershell|pwsh|iex|invoke-expression)\\b"),
            Pattern.compile("(?is)\\b(rd|rmdir|del|erase|remove-item)\\b[^;&|]*(?:[a-z]:[\\\\/]|%userprofile%|\\$env:userprofile|\\$home|~|\\.\\.[/\\\\])"),
            Pattern.compile("(?is)\\bfind\\s+[\"']?/(?:[\\s\"']|$)"),
            Pattern.compile("(?i)\\bchmod\\b[^;&|\\r\\n]*\\b0?777\\b[^;&|\\r\\n]*\\s[\"']?/[\"']?(?=\\s|[;&|]|$)"),
            Pattern.compile(":\\(\\)\\s*\\{\\s*:\\s*\\|\\s*:\\s*&\\s*\\}\\s*;\\s*:"));

    private CommandGuard()
    {
    }

    public static void check(String command)
    {
        if (command == null || command.isBlank())
        {
            throw new PolicyException("命令不能为空");
        }
        for (Pattern rule : DENY)
        {
            if (rule.matcher(command).find())
            {
                throw new PolicyException("命令命中危险操作拒绝规则，未执行");
            }
        }
    }
}
