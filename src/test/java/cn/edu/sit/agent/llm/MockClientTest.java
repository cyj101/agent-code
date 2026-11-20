package cn.edu.sit.agent.llm;

import org.junit.jupiter.api.Test;

import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MockClientTest {
    @Test
    void echoesLastUserInputByWholeUnicodeCodePoint() throws Exception {
        List<String> pieces = new ArrayList<>();
        MockClient client = new MockClient(0);

        ChatResponse response = client.chat(List.of(Message.system("instructions"), Message.user("old"),
                Message.assistant("previous"), Message.user("你好😀")), List.of(), pieces::add);

        assertEquals(List.of("你", "好", "😀"), pieces);
        assertEquals("你好😀", response.content());
        assertEquals("stop", response.finishReason());
        assertNull(response.usage());
        assertFalse(response.hasToolCalls());
        assertEquals("mock", client.getProviderName());
        assertEquals("mock-default", client.getModelName());
    }

    @Test
    void deterministicResponseAlsoWorksWithoutSink() throws Exception {
        MockClient client = new MockClient(0);
        List<Message> messages = List.of(Message.user("echo"));
        assertEquals(client.chat(messages, null), client.chat(messages, null, null));
    }

    @Test
    void missingUserMessageFailsExplicitly() {
        LlmException failure = assertThrows(LlmException.class,
                () -> new MockClient(0).chat(List.of(Message.system("system")), null));
        assertEquals(LlmFailureClassifier.Category.INVALID_REQUEST, failure.category());
    }

    @Test
    void interruptedRequestDoesNotDeliverText() {
        List<String> pieces = new ArrayList<>();
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class,
                    () -> new MockClient(0).chat(List.of(Message.user("text")), null, pieces::add));
            assertTrue(pieces.isEmpty());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
