package cn.edu.sit.agent.hitl;

import java.util.Objects;

public record ApprovalResult(Decision decision, String modifiedArguments)
{
    public enum Decision
    {APPROVE, APPROVE_ALL, REJECT, SKIP, MODIFY}

    public ApprovalResult
    {
        Objects.requireNonNull(decision);
        if (decision == Decision.MODIFY && (modifiedArguments == null || modifiedArguments.isBlank()))
        {
            throw new IllegalArgumentException("修改后的参数不能为空");
        }
    }

    public static ApprovalResult of(Decision decision)
    {
        return new ApprovalResult(decision, null);
    }

    public static ApprovalResult modify(String arguments)
    {
        return new ApprovalResult(Decision.MODIFY, arguments);
    }
}
