package cn.edu.sit.agent.plan;

import cn.edu.sit.agent.llm.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PlannerTest {
    static final String VALID = """
            {"summary":"summary","tasks":[{"id":"a","description":"read","type":"FILE_READ","dependencies":[]}]}
            """.strip();
    private Planner parser() { return new Planner(client(new ChatResponse(VALID, "", List.of(), "stop", null))); }
    static LlmClient client(ChatResponse response) {
        return new LlmClient() {
            public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) { return response; }
            public String getProviderName() { return "test"; }
            public String getModelName() { return "test"; }
        };
    }
    @Test void acceptsPlainAndFencedJsonAndKeepsIds() throws Exception {
        for (String value : List.of(VALID, "```json\n" + VALID + "\n```", "```\n" + VALID + "\n```")) {
            assertEquals("a", parser().parsePlan("goal", value).getTask("a").getId());
        }
    }
    @Test void acceptsForwardReferences() throws Exception {
        String json = "{\"summary\":\"s\",\"tasks\":[{\"id\":\"a\",\"description\":\"A\",\"type\":\"ANALYSIS\",\"dependencies\":[\"b\"]},{\"id\":\"b\",\"description\":\"B\",\"type\":\"ANALYSIS\",\"dependencies\":[]}]}";
        assertEquals(List.of("b", "a"), parser().parsePlan("goal", json).getExecutionOrder());
    }
    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{}", "{\"summary\":\"s\",\"tasks\":[]}",
            "{\"summary\":\"s\",\"tasks\":{}}", "{\"summary\":\"s\",\"summary\":\"s\",\"tasks\":[]}"})
    void rejectsInvalidRoot(String json) { assertThrows(IOException.class, () -> parser().parsePlan("goal", json)); }
    @Test void rejectsTrailingTextMalformedFencesAndDuplicateKeys() {
        for (String json : List.of(VALID + " trailing", VALID + " {}", "```json\n" + VALID,
                "prefix\n```json\n" + VALID + "\n```", VALID.replace("\"id\":\"a\"", "\"id\":\"a\",\"id\":\"b\""))) {
            assertThrows(IOException.class, () -> parser().parsePlan("goal", json), json);
        }
    }
    @Test void rejectsMissingExtraAndWronglyTypedFields() {
        for (String json : List.of(VALID.replace("\"summary\":\"summary\",", ""),
                VALID.replace("\"summary\":\"summary\"", "\"summary\":4"),
                VALID.replace("\"summary\":\"summary\"", "\"summary\":\"summary\",\"extra\":true"),
                VALID.replace("\"id\":\"a\"", "\"id\":2"),
                VALID.replace("\"id\":\"a\"", "\"id\":\" \""),
                VALID.replace("\"description\":\"read\"", "\"description\":null"),
                VALID.replace("\"description\":\"read\"", "\"description\":\"\""),
                VALID.replace("\"type\":\"FILE_READ\"", "\"type\":\"unknown\""),
                VALID.replace("\"type\":\"FILE_READ\"", "\"type\":\"FILE_READ\",\"status\":\"COMPLETED\""),
                VALID.replace("\"dependencies\":[]", "\"dependencies\":null"),
                VALID.replace("\"dependencies\":[]", "\"dependencies\":[1]"))) {
            assertThrows(IOException.class, () -> parser().parsePlan("goal", json), json);
        }
    }
    @Test void rejectsDuplicateIdsUnknownDependenciesAndCycles() {
        String node = "{\"id\":\"a\",\"description\":\"A\",\"type\":\"ANALYSIS\",\"dependencies\":[]}";
        assertThrows(IOException.class, () -> parser().parsePlan("goal", "{\"summary\":\"s\",\"tasks\":[" + node + "," + node + "]}"));
        for (String dependency : List.of("a", "missing")) {
            assertThrows(IOException.class, () -> parser().parsePlan("goal", VALID.replace("\"dependencies\":[]", "\"dependencies\":[\"" + dependency + "\"]")));
        }
    }
    @Test void planningSendsOnlySystemAndUserWithoutToolsAndDoesNotRetryInvalidJson() {
        AtomicInteger calls = new AtomicInteger();
        LlmClient client = new LlmClient() {
            public ChatResponse chat(List<Message> messages, List<ToolSpec> tools, StreamSink sink) {
                calls.incrementAndGet();
                assertEquals(2, messages.size()); assertEquals("system", messages.get(0).role());
                assertEquals("goal", messages.get(1).content()); assertTrue(tools.isEmpty());
                return new ChatResponse("not-json", "", List.of(), "stop", null);
            }
            public String getProviderName() { return "test"; }
            public String getModelName() { return "test"; }
        };
        assertThrows(IOException.class, () -> new Planner(client).createPlan("goal"));
        assertEquals(1, calls.get());
    }
    @Test void rejectsNativeToolCallsAndIncompleteResponses() {
        assertThrows(IOException.class, () -> new Planner(client(new ChatResponse(VALID, "", List.of(new ToolCall("x", "read_file", "{}")), "stop", null))).createPlan("goal"));
        assertThrows(IOException.class, () -> new Planner(client(new ChatResponse(VALID, "", List.of(), "length", null))).createPlan("goal"));
    }
    @Test void serializationRoundTripKeepsEdges() throws Exception {
        Planner planner = parser();
        ExecutionPlan plan = planner.parsePlan("goal", VALID);
        assertEquals(List.of("a"), planner.parsePlan("goal", planner.toJson(plan)).getExecutionOrder());
    }
}
