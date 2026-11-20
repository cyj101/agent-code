package cn.edu.sit.agent.llm;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LlmTypesTest {
    @Test
    void protectsMessageAndResponseCollectionsFromCallerMutation() {
        List<ToolCall> calls = new ArrayList<>(List.of(new ToolCall("id", "echo", "{}")));
        List<Message.ImagePart> images = new ArrayList<>(List.of(new Message.ImagePart("reserved")));
        Message message = new Message("assistant", null, calls, null, "reason", images);
        ChatResponse response = new ChatResponse(null, null, calls, "tool_calls", null);
        calls.clear();
        images.clear();

        assertEquals(1, message.toolCalls().size());
        assertEquals(1, message.imageParts().size());
        assertEquals(1, response.toolCalls().size());
        assertTrue(response.hasToolCalls());
        assertEquals("", response.content());
        assertEquals("", response.reasoningContent());
        assertThrows(UnsupportedOperationException.class, () -> response.toolCalls().clear());
    }

    @Test
    void replayHelpersPreserveToolLinkAndReasoning() {
        ToolCall call = new ToolCall("id", "echo", "not-validated-here");
        ChatResponse response = new ChatResponse("answer", "reason", List.of(call), "tool_calls", new Usage(1, 2));

        Message message = Message.assistant(response);

        assertEquals("assistant", message.role());
        assertEquals("reason", message.reasoningContent());
        assertEquals(response.toolCalls(), message.toolCalls());
        assertEquals("id", Message.tool("id", "result").toolCallId());
        assertThrows(IllegalArgumentException.class, () -> Message.tool("", "result"));
    }

    @Test
    void toolSchemaIsDefensivelyCopiedOnInputAndOutput() throws Exception {
        ObjectNode schema = (ObjectNode) Json.parse("{\"type\":\"object\"}");
        ToolSpec spec = new ToolSpec("echo", "description", schema);
        schema.put("type", "array");
        ((ObjectNode) spec.parameters()).put("type", "string");

        assertEquals("object", spec.parameters().path("type").asText());
        assertThrows(IllegalArgumentException.class,
                () -> new ToolSpec("echo", "description", Json.parse("[]")));
    }

    @Test
    void usageRejectsNegativeCountsAndToolCallsNeedIdentity() {
        assertThrows(IllegalArgumentException.class, () -> new Usage(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ToolCall("", "echo", "{}"));
        assertThrows(IllegalArgumentException.class, () -> new ToolCall("id", "", "{}"));
    }
}
