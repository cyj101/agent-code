package cn.edu.sit.agent.llm;

import java.util.List;

public record ChatResponse(String content, String reasoningContent, List<ToolCall> toolCalls,
                           String finishReason, Usage usage) {
    public ChatResponse {
        content = content == null ? "" : content;
        reasoningContent = reasoningContent == null ? "" : reasoningContent;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}
