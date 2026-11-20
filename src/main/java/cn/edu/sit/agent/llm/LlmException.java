package cn.edu.sit.agent.llm;

import java.io.IOException;

/** Structured failure with a safe message; raw response bodies are never attached. */
public final class LlmException extends IOException {
    private final LlmFailureClassifier.Category category;
    private final int statusCode;
    private final String retryAfter;

    LlmException(LlmFailureClassifier.Category category, String message) {
        this(category, message, 0, null);
    }

    private LlmException(LlmFailureClassifier.Category category, String message,
                         int statusCode, String retryAfter) {
        super(message);
        this.category = category;
        this.statusCode = statusCode;
        this.retryAfter = retryAfter;
    }

    static LlmException http(int code, String retryAfter) {
        return new LlmException(LlmFailureClassifier.httpCategory(code),
                "LLM HTTP 请求失败，状态码 " + code, code, retryAfter);
    }

    public LlmFailureClassifier.Category category() {
        return category;
    }

    public int statusCode() {
        return statusCode;
    }

    String retryAfter() {
        return retryAfter;
    }
}
