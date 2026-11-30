package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.llm.*;
import cn.edu.sit.agent.tool.*;
import java.io.IOException;
import java.util.*;

public final class MemoryTestSupport {
    private MemoryTestSupport() { }
    @FunctionalInterface public interface Script { ChatResponse run(List<Message> messages, List<ToolSpec> tools) throws IOException; }
    public static LlmClient client(Script script) {
        return new LlmClient() {
            public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException {
                ChatResponse response = script.run(messages, tools);
                if (sink != null) sink.onContentDelta(response.content());
                return response;
            }
            public String getProviderName() { return "test"; }
            public String getModelName() { return "test"; }
        };
    }
    public static ChatResponse answer(String content) { return new ChatResponse(content, "", List.of(), "stop", null); }
    public static String summary() { return String.join("\n", ConversationHistoryCompactor.HEADINGS.stream().map(h -> h + "\n保留必要事实。").toList()); }
    public static ConversationHistory history() {
        ConversationHistory history = new ConversationHistory(); history.add(Message.system("base"), ConversationHistory.Origin.SYSTEM); return history;
    }
    public static void transaction(ConversationHistory history, String id, String content, ToolExecutionResult.Error error) {
        ToolCall call = new ToolCall(id, "read_file", "{\"path\":\"pom.xml\"}");
        history.add(Message.assistant(new ChatResponse("", "", List.of(call), "tool_calls", null)), ConversationHistory.Origin.ASSISTANT);
        history.add(Message.tool(id, ToolExecutionResult.of(call, content, error).messageContent()), ConversationHistory.Origin.TOOL);
    }
}
