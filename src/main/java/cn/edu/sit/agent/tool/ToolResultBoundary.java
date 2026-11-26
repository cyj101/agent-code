package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.util.Map;

/** Changes presentation only: tool text never grants authorization. */
public final class ToolResultBoundary {
    private ToolResultBoundary() { }

    public static String wrap(String name, String content) {
        String safeName = name == null || name.isBlank() ? "unknown" : name.replaceAll("[^A-Za-z0-9_.:-]", "_");
        return "<tool_result tool=\"" + safeName + "\" trust=\"untrusted-data\">\n"
                + neutralize(content == null ? "" : content) + "\n</tool_result>";
    }

    public static String wrap(ToolExecutionResult result) {
        try {
            String body = Json.write(Map.of("tool", result.name(), "successful", result.successful(),
                    "error", result.error().name(), "content", result.content()));
            // Keep the JSON envelope parseable while preventing forged markup.
            return wrap(result.name(), body.replace("<", "\\u003c").replace(">", "\\u003e"));
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("Cannot encode tool result");
        }
    }

    public static String neutralize(String content) { return content.replace("<", "&lt;"); }
}
