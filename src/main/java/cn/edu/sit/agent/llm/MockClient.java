package cn.edu.sit.agent.llm;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

/** Offline deterministic echo, delivered by Unicode code point rather than UTF-16 half. */
public final class MockClient implements LlmClient {
    private final long delayMillis;

    public MockClient() {
        this(20);
    }

    MockClient(long delayMillis) {
        if (delayMillis < 0) {
            throw new IllegalArgumentException("Delay must not be negative");
        }
        this.delayMillis = delayMillis;
    }

    @Override
    public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) throws IOException {
        String text = null;
        if (messages != null) {
            for (int i = messages.size() - 1; i >= 0; i--) {
                Message message = messages.get(i);
                if ("user".equals(message.role())) {
                    if (!message.imageParts().isEmpty()) {
                        throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "本阶段尚不支持图片输入");
                    }
                    text = message.content();
                    break;
                }
            }
        }
        if (text == null) {
            throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "mock 需要一条用户文本消息");
        }
        StreamSink consumer = sink == null ? StreamSink.NO_OP : sink;
        for (int offset = 0; offset < text.length(); ) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("mock 请求被中断");
            }
            int codePoint = text.codePointAt(offset);
            consumer.onContentDelta(new String(Character.toChars(codePoint)));
            offset += Character.charCount(codePoint);
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("mock 请求被中断");
                }
            }
        }
        return new ChatResponse(text, "", List.of(), "stop", null);
    }

    @Override
    public String getProviderName() {
        return "mock";
    }

    @Override
    public String getModelName() {
        return "mock-default";
    }
}
