package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.agent.AgentRole;
import cn.edu.sit.agent.util.Json;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Offline responses for the team's project-report example. */
final class TeamMockReplies {
    private static final String GOAL = "分析这个项目并输出结构报告";
    private static final Pattern JAVA_RELEASE = Pattern.compile("<maven\\.compiler\\.release>\\s*([^<]+)");
    private static final String BUILD = "read_build";
    private static final String STRUCTURE = "read_structure";

    private TeamMockReplies() { }

    static ChatResponse reply(String system, String input, Message last, List<ToolSpec> tools) throws IOException {
        if (AgentRole.PLANNER.matchesPrompt(system)) {
            if (!GOAL.equals(input.strip())) throw new IOException("团队 mock 仅支持演示目标 " + GOAL);
            return result(Map.of("summary", "依据 Maven 构建文件和 src 目录生成结构报告",
                    "steps", List.of(step(BUILD, "分析 pom.xml"), step(STRUCTURE, "检查 src 结构"))));
        }
        if (AgentRole.WORKER.matchesPrompt(system)) return worker(input, last, tools);
        if (AgentRole.REVIEWER.matchesPrompt(system)) {
            boolean approved = input.contains("实际工具证据\n<tool_result")
                    && input.contains("\n状态 NONE") && input.contains("待审查交付\n<tool_result");
            return result(Map.of("approved", approved, "issues",
                    approved ? List.of() : List.of("需要当前任务的实际工具证据")));
        }
        return null;
    }

    private static ChatResponse worker(String input, Message last, List<ToolSpec> tools) throws IOException {
        boolean build = input.contains("\n当前任务 " + BUILD + " [FILE_READ]");
        String tool = build ? "read_file" : "list_dir";
        String path = build ? "pom.xml" : "src";
        if ("tool".equals(last.role())) {
            String envelope = last.content();
            int start = envelope.indexOf('\n');
            int end = envelope.lastIndexOf("\n</tool_result>");
            if (start < 0 || end <= start) return blocked("工具结果缺少正文");
            var data = Json.parse(envelope.substring(start + 1, end));
            if (!data.path("successful").asBoolean()) return blocked("无法读取 " + path);
            String content = data.path("content").asText();
            String report;
            if (build) {
                if (!content.contains("<project")) return blocked("pom.xml 缺少 Maven project 元素");
                var java = JAVA_RELEASE.matcher(content);
                report = java.find() ? "pom.xml 使用 Maven，编译目标为 Java " + java.group(1).strip() + "。"
                        : "pom.xml 使用 Maven。编译目标以构建文件为准。";
            } else {
                var directories = Json.parse(content);
                if (!directories.isArray()) return blocked("无法解析 src 的直接条目");
                var entries = new java.util.ArrayList<String>();
                for (var entry : directories) entries.add(entry.asText());
                report = "src 有 " + entries.size() + " 个直接条目 " + String.join("、", entries) + "。";
            }
            return result(Map.of("status", "completed", "result", report));
        }
        if (tools.stream().noneMatch(spec -> tool.equals(spec.name()))) return blocked("当前角色缺少 " + tool);
        return MockClient.toolCall(tool, Map.of("path", path));
    }

    private static Map<String, Object> step(String id, String description) {
        return Map.of("id", id, "role", "WORKER", "description", description,
                "type", "FILE_READ", "dependencies", List.of());
    }

    private static ChatResponse blocked(String reason) throws IOException {
        return result(Map.of("status", "blocked", "reason", reason));
    }

    private static ChatResponse result(Map<String, ?> json) throws IOException {
        return new ChatResponse(Json.write(json), "", List.of(), "stop", null);
    }
}
