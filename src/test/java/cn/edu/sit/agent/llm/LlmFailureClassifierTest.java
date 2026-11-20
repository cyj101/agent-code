package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLException;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LlmFailureClassifierTest {
    @Test
    void classifiesRecoverableConnectionsIncludingTruncatedHttpBodies() {
        for (IOException failure : List.of(new EOFException(), new SocketTimeoutException(),
                new ConnectException(), new UnknownHostException(),
                new ProtocolException("unexpected end of stream"))) {
            assertEquals(LlmFailureClassifier.Category.TRANSIENT, LlmFailureClassifier.classify(failure));
        }
    }

    @Test
    void distinguishesHttpAuthenticationRequestAndServerErrors() {
        assertEquals(LlmFailureClassifier.Category.AUTHENTICATION,
                LlmFailureClassifier.classify(LlmException.http(401, null)));
        assertEquals(LlmFailureClassifier.Category.INVALID_REQUEST,
                LlmFailureClassifier.classify(LlmException.http(400, null)));
        assertEquals(LlmFailureClassifier.Category.TRANSIENT,
                LlmFailureClassifier.classify(LlmException.http(503, null)));
        assertEquals(LlmFailureClassifier.Category.INVALID_RESPONSE,
                LlmFailureClassifier.classify(LlmException.http(501, null)));
    }

    @Test
    void doesNotRetryTlsMalformedJsonOtherProtocolErrorsOrUserInterrupts() {
        IOException json = assertThrows(IOException.class, () -> Json.parse("{broken"));
        for (IOException failure : List.of(json, new SSLException("secret"), new ProtocolException("bad status"))) {
            assertEquals(LlmFailureClassifier.Category.INVALID_RESPONSE, LlmFailureClassifier.classify(failure));
        }
        assertEquals(LlmFailureClassifier.Category.CANCELLED,
                LlmFailureClassifier.classify(new InterruptedIOException()));
    }

    @Test
    void diagnosticsNeverIncludeRawExceptionText() {
        assertFalse(LlmFailureClassifier.describe(new IOException("sample-private-key"))
                .contains("sample-private-key"));
        assertTrue(LlmFailureClassifier.describe(LlmException.http(429, null)).contains("HTTP 429"));
        assertEquals(LlmFailureClassifier.Category.UNKNOWN, LlmFailureClassifier.classify(null));
    }
}
