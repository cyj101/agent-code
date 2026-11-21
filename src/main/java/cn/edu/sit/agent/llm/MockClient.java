package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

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
        CancellationContext.throwIfCancelled();
        String text = null;
        int userIndex = -1;
        if (messages != null) {
            for (int i = messages.size() - 1; i >= 0; i--) {
                Message message = messages.get(i);
                if ("user".equals(message.role())) {
                    if (!message.imageParts().isEmpty()) {
                        throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "本阶段尚不支持图片输入");
                    }
                    text = message.content();
                    userIndex = i;
                    break;
                }
            }
        }
        if (text == null) {
            throw new LlmException(LlmFailureClassifier.Category.INVALID_REQUEST, "mock 需要一条用户文本消息");
        }
        if (text.contains("不要再调用任何工具")) {
            return echo("已完成：已记录已有工具结果。\n已验证：以工具实际返回为准。"
                    + "\n未完成：安全阀已停止继续执行。\n下一步：调整策略或预算后继续。", sink);
        }
        Message last = messages.get(messages.size() - 1);
        if ("tool".equals(last.role()) && messages.size() - 1 > userIndex) {
            String wrapped = last.content();
            int start = wrapped.indexOf('\n');
            int end = wrapped.lastIndexOf("\n</tool_result>");
            if (start >= 0 && end > start) {
                JsonNode data = Json.parse(wrapped.substring(start + 1, end));
                String answer = data.path("successful").asBoolean()
                        ? ("list_dir".equals(data.path("tool").asText())
                        ? "当前目录条目：" : "回显结果：") + data.path("content").asText()
                        : "工具未成功：" + data.path("content").asText();
                return echo(answer, sink);
            }
        }
        if ("列出当前目录".equals(text.strip()) && hasTool(tools, "list_dir")) {
            return new ChatResponse("", "", List.of(new ToolCall("mock_" + java.util.UUID.randomUUID(),
                    "list_dir", "{\"path\":\".\"}")), "tool_calls", null);
        }
        if (text.startsWith("echo ") && hasTool(tools, "echo")) {
            return new ChatResponse("", "", List.of(new ToolCall("mock_" + java.util.UUID.randomUUID(),
                    "echo", Json.write(java.util.Map.of("text", text.substring(5))))), "tool_calls", null);
        }
        return echo(text, sink);
    }

    private static boolean hasTool(List<ToolSpec> tools, String name) {
        return tools != null && tools.stream().anyMatch(tool -> name.equals(tool.name()));
    }

    private ChatResponse echo(String text, StreamSink sink) throws IOException {
        StreamSink consumer = sink == null ? StreamSink.NO_OP : sink;
        for (int offset = 0; offset < text.length(); ) {
            CancellationContext.throwIfCancelled();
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
