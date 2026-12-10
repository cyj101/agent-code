package cn.edu.sit.agent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Set;

record TeamReviewVerdict(boolean approved, String feedback) {
    static TeamReviewVerdict parse(String reply) throws IOException {
        JsonNode node = TeamStructuredReply.object(reply);
        TeamStructuredReply.fields(node, Set.of("approved", "summary", "issues", "suggestions"));
        JsonNode approved = node.path("approved");
        if (!approved.isBoolean()) throw new IOException("审查需要布尔值 approved");
        String summary = node.has("summary") ? TeamStructuredReply.text(node.get("summary"), 1000) : "";
        String issues = feedback(node.get("issues"));
        String suggestions = feedback(node.get("suggestions"));
        if (approved.booleanValue() && !issues.isEmpty()) throw new IOException("通过的审查结论仍包含未解决问题");
        String details = String.join("\n", java.util.stream.Stream.of(summary, issues, suggestions)
                .filter(value -> !value.isBlank()).toList());
        return new TeamReviewVerdict(approved.booleanValue(),
                details.isEmpty() ? (approved.booleanValue() ? "复核通过" : "请重新核对交付与实际证据") : details);
    }

    private static String feedback(JsonNode array) throws IOException {
        if (array == null) return "";
        if (!array.isArray() || array.size() > 10) throw new IOException("审查意见必须是有界数组");
        var lines = new ArrayList<String>();
        for (JsonNode item : array) lines.add(TeamStructuredReply.text(item, 600));
        return String.join("\n", lines);
    }
}
