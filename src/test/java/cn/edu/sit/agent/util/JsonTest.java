package cn.edu.sit.agent.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JsonTest {
    record Example(String text, int count) { }

    @Test
    void roundTripsRecordsIncludingUnicodeAndEscaping() throws JsonProcessingException {
        Example value = new Example("你好\n\"Agent\"", 17);

        assertEquals(value, Json.read(Json.write(value), Example.class));
    }

    @Test
    void readsGenericCollectionsWithTypeInformation() throws JsonProcessingException {
        Map<String, List<Example>> value = Map.of("items", List.of(new Example("项目", 1)));

        Map<String, List<Example>> decoded = Json.read(Json.write(value), new TypeReference<>() { });

        assertEquals(value, decoded);
    }

    @Test
    void parsesTreesAndJsonNull() throws JsonProcessingException {
        assertEquals(17, Json.parse("{\"java\":17}").get("java").asInt());
        assertTrue(Json.parse("null").isNull());
        assertEquals("null", Json.write(null));
    }

    @Test
    void rejectsMalformedJsonAndTypeMismatches() {
        assertThrows(JsonProcessingException.class, () -> Json.parse("{broken"));
        assertThrows(JsonProcessingException.class, () -> Json.read("[]", Example.class));
        assertThrows(JsonProcessingException.class, () -> Json.parse("{} {}"));
        assertThrows(JsonProcessingException.class, () -> Json.read("null false", Example.class));
        assertThrows(IllegalArgumentException.class, () -> Json.parseUnchecked("{broken"));
    }
}
