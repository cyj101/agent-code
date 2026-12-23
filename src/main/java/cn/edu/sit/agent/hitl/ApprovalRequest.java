package cn.edu.sit.agent.hitl;

import cn.edu.sit.agent.llm.ToolCall;

import java.nio.file.Path;

public record ApprovalRequest(ToolCall call, ApprovalPolicy.Risk risk, Path target, String note)
{
}
