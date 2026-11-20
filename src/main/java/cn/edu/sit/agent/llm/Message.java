package cn.edu.sit.agent.llm;

import java.util.List;
import java.util.Objects;
import java.util.Set;

public record Message(String role, String content, List<ToolCall> toolCalls, String toolCallId,
                      String reasoningContent, List<ImagePart> imageParts) {
    public Message {
        if (!Set.of("system", "user", "assistant", "tool").contains(Objects.requireNonNull(role, "role"))) {
            throw new IllegalArgumentException("Unsupported message role");
        }
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        imageParts = imageParts == null ? List.of() : List.copyOf(imageParts);
        if ("tool".equals(role) && (toolCallId == null || toolCallId.isBlank())) {
            throw new IllegalArgumentException("Tool messages need a tool call ID");
        }
    }

    public Message(String role, String content) {
        this(role, content, List.of(), null, null, List.of());
    }

    public static Message system(String content) {
        return new Message("system", content);
    }

    public static Message user(String content) {
        return new Message("user", content);
    }

    public static Message assistant(String content) {
        return new Message("assistant", content);
    }

    public static Message assistant(ChatResponse response) {
        return new Message("assistant", response.content(), response.toolCalls(), null,
                response.reasoningContent(), List.of());
    }

    public static Message tool(String toolCallId, String content) {
        return new Message("tool", content, List.of(), toolCallId, null, List.of());
    }

    /** Reserved shape only; phase-01 transport rejects image input explicitly. */
    public record ImagePart(String url) {
        public ImagePart {
            Objects.requireNonNull(url, "url");
        }
    }
}
