package cn.edu.sit.agent.llm;

import java.io.IOException;
import java.util.List;

/** One model request; interpreting or executing tool calls belongs to the caller. */
public interface LlmClient {
    ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException;

    /** A single attempt. Providers with transport retries must override this method. */
    default ChatResponse chatOnce(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException {
        return chat(messages, tools, sink);
    }

    default ChatResponse chat(List<Message> messages, List<ToolSpec> tools) throws IOException {
        return chat(messages, tools, StreamSink.NO_OP);
    }

    String getProviderName();

    String getModelName();

    /** Conservative request-window baseline for models with no declared window. */
    default int maxContextWindow() { return 128_000; }

    default boolean supportsPromptCaching() { return !ModelProfile.NO_CACHE.equals(promptCacheMode()); }

    default String promptCacheMode() { return ModelProfile.NO_CACHE; }

    default boolean supportsImageInput() { return false; }
}
