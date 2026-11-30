package cn.edu.sit.agent.memory;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MemoryConflictDetectorTest {
    private MemoryEntry fact(String content, String project) { return MemoryEntry.fact(content, "project", project, false); }
    @Test void numericVariantsArePossibleConflictsRatherThanDuplicates() {
        var a = fact("JDK 是 17", "A"); var b = fact("JDK 是 21", "A");
        assertFalse(MemoryDeduplicator.duplicate(a, b)); assertTrue(new MemoryConflictDetector().possibleConflict(a, b));
    }
    @Test void normalizedDuplicatesPreserveVersionAndCodeDifferences() {
        assertTrue(MemoryDeduplicator.duplicate(fact("ＪＤＫ 是 17。", "A"), fact("jdk是17", "A")));
        assertFalse(MemoryDeduplicator.duplicate(fact("C++", "A"), fact("C", "A")));
        assertFalse(MemoryDeduplicator.duplicate(fact("v1.7", "A"), fact("v17", "A")));
    }
    @Test void scopeAndProjectSeparateDomains() {
        assertFalse(new MemoryConflictDetector().possibleConflict(fact("JDK 是 17", "A"), fact("JDK 是 21", "B")));
        assertFalse(MemoryDeduplicator.duplicate(fact("same", "A"), MemoryEntry.fact("same", "global", "A", false)));
    }
    @Test void diceUsesMultisetsAndDoesNotPretendToUnderstandMeaning() {
        assertEquals(1, MemoryConflictDetector.dice("aaaa", "aaaa"));
        assertEquals(0, MemoryConflictDetector.dice("a", "a"));
        assertEquals(0, MemoryConflictDetector.dice("abcd", "wxyz"));
        assertTrue(MemoryConflictDetector.dice("生产环境使用Java17", "生产环境使用Java21") >= .8);
    }
}
