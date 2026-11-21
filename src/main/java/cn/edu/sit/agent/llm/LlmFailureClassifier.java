package cn.edu.sit.agent.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import cn.edu.sit.agent.runtime.CancellationContext;

import javax.net.ssl.SSLException;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.ProtocolException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

/** Stable categories shared by retry decisions and user-facing diagnostics. */
public final class LlmFailureClassifier {
    private LlmFailureClassifier() {
    }

    public static Category classify(IOException failure) {
        if (CancellationContext.isCancelled()) {
            return Category.CANCELLED;
        }
        if (failure instanceof LlmException typed) {
            return typed.category();
        }
        if (failure instanceof JsonProcessingException || failure instanceof SSLException) {
            return Category.INVALID_RESPONSE;
        }
        if (failure instanceof SocketTimeoutException || failure instanceof ConnectException
                || failure instanceof UnknownHostException || failure instanceof EOFException
                || failure instanceof SocketException) {
            return Category.TRANSIENT;
        }
        if (failure instanceof ProtocolException) {
            return "unexpected end of stream".equalsIgnoreCase(failure.getMessage())
                    ? Category.TRANSIENT : Category.INVALID_RESPONSE;
        }
        if (failure instanceof InterruptedIOException) {
            return Category.CANCELLED;
        }
        return Category.UNKNOWN;
    }

    static Category httpCategory(int code) {
        return switch (code) {
            case 408, 429, 500, 502, 503, 504 -> Category.TRANSIENT;
            case 401, 403 -> Category.AUTHENTICATION;
            default -> code >= 400 && code < 500 ? Category.INVALID_REQUEST : Category.INVALID_RESPONSE;
        };
    }

    public static String describe(IOException failure) {
        String message = switch (classify(failure)) {
            case TRANSIENT -> "连接、限流或响应中断，请稍后重试";
            case AUTHENTICATION -> "认证失败，请检查本地 API Key 和权限";
            case INVALID_REQUEST -> "请求无效，请检查模型名称和请求参数";
            case INVALID_RESPONSE -> "服务返回了无效响应";
            case CANCELLED -> "请求已中断";
            case UNKNOWN -> "请求失败，请检查连接和配置";
        };
        return failure instanceof LlmException typed && typed.statusCode() != 0
                ? message + "（HTTP " + typed.statusCode() + "）" : message;
    }

    public enum Category {
        TRANSIENT, AUTHENTICATION, INVALID_REQUEST, INVALID_RESPONSE, CANCELLED, UNKNOWN
    }
}
