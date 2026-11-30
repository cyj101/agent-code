package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.util.Json;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static cn.edu.sit.agent.memory.MemoryTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class AutoFactExtractorTest {
    @Test void acceptsOnlyVerbatimContinuousUserQuotes() throws Exception {
        AutoFactExtractor extractor = new AutoFactExtractor(client((m,t) -> answer(Json.write(Map.of("facts", List.of(Map.of("quote", "本项目使用 Java 17"), Map.of("quote", "本项目使用 Java 21")))))));
        assertEquals(List.of("本项目使用 Java 17"), extractor.extract("本项目使用 Java 17。"));
    }
    @Test void sensitiveSentencesAreFilteredBeforeAnyModelRequest() throws Exception {
        AutoFactExtractor extractor = new AutoFactExtractor(client((m,t) -> {
            assertFalse(m.get(1).content().contains("password")); assertFalse(m.get(1).content().contains("sensitive-value"));
            assertTrue(t.isEmpty()); return answer("{\"facts\":[{\"quote\":\"本项目使用 Java 17\"}]}");
        }));
        assertEquals(List.of("本项目使用 Java 17"), extractor.extract("本项目使用 Java 17。password=sensitive-value。"));
    }
    @Test void questionsCorrectionsQuotedExamplesTemporaryAndTooLongInputsSkipModel() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AutoFactExtractor extractor = new AutoFactExtractor(client((m,t) -> { calls.incrementAndGet(); return answer("{\"facts\":[]}"); }));
        for (String input : List.of("项目现在用什么 JDK？", "之前文档说“项目使用 Java 21”，但已经过时。", "例如项目使用Java17。", "这次项目临时用Java21。", "api_key=secret 本项目配置", "本项目" + "x".repeat(5000))) assertTrue(extractor.extract(input).isEmpty());
        assertEquals(0, calls.get());
    }
    @Test void malformedExtraFieldsAndNonVerbatimOutputAreRejected() throws Exception {
        for (String output : List.of("not json", "{\"facts\":[],\"extra\":true}", "{\"facts\":[{\"quote\":\"项目使用Java21\"}]}", "{\"facts\":[{\"quote\":\"项目使用Java17\",\"extra\":true}]}")) {
            assertTrue(new AutoFactExtractor(client((m,t) -> answer(output))).extract("项目使用Java17。").isEmpty());
        }
    }
}
