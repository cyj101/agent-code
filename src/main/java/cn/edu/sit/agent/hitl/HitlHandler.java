package cn.edu.sit.agent.hitl;

import java.io.InterruptedIOException;

@FunctionalInterface
public interface HitlHandler
{
    ApprovalResult request(ApprovalRequest request) throws InterruptedIOException;
}
