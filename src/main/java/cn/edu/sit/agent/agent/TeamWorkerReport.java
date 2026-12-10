package cn.edu.sit.agent.agent;

import java.io.IOException;
import java.util.Set;

record TeamWorkerReport(String result, String blockedReason)
{
    static TeamWorkerReport parse(String reply) throws IOException
    {
        var node = TeamStructuredReply.object(reply);
        TeamStructuredReply.fields(node, Set.of("status", "result", "reason"));
        return switch (TeamStructuredReply.text(node.get("status"), 16))
        {
            case "completed" ->
            {
                if (node.has("reason")) throw new IOException("completed 不应包含 reason");
                yield new TeamWorkerReport(TeamStructuredReply.text(node.get("result"), 16_000), "");
            }
            case "blocked" -> new TeamWorkerReport(node.has("result")
                    ? TeamStructuredReply.text(node.get("result"), 16_000) : "",
                    TeamStructuredReply.text(node.get("reason"), 2000));
            default -> throw new IOException("Worker 状态必须是 completed 或 blocked");
        };
    }
}
