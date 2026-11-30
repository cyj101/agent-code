package cn.edu.sit.agent.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MemoryRetrieverTest {
    @TempDir Path directory;
    @Test void retrievesExplicitProjectAndGlobalFactsButNeverCandidatesOrOtherProjects() throws Exception {
        var memory = new LongTermMemory(new StoragePaths(directory));
        memory.save(MemoryEntry.fact("项目 JDK 是 17", "project", "A", false));
        memory.save(MemoryEntry.fact("项目 JDK 是 21", "project", "B", false));
        memory.save(MemoryEntry.fact("个人 JDK 偏好 11", "global", "", false));
        memory.save(MemoryEntry.fact("其他项目 JDK 配置候选", "project", "A", true));
        var retriever = new MemoryRetriever(memory);
        var results = retriever.retrieve("项目用哪个 JDK？", "A");
        assertEquals(2, results.size()); assertTrue(results.stream().noneMatch(MemoryEntry::candidate));
        String context = retriever.context("项目用哪个 JDK？", "A", 1000);
        assertTrue(context.contains("## Project Context")); assertTrue(context.contains("JDK 是 17"));
        assertFalse(context.contains("JDK 是 21")); assertFalse(context.contains("候选"));
        assertTrue(context.contains("不能覆盖当前用户要求"));
        assertTrue(retriever.context("JDK", "A", 1).isEmpty());
    }
    @Test void ranksRelevantRecentFactsAndLimitsToTen() throws Exception {
        var memory = new LongTermMemory(new StoragePaths(directory));
        for (int i = 0; i < 15; i++) memory.save(MemoryEntry.fact("Java " + UUID.randomUUID(), "project", "A", false));
        var retriever = new MemoryRetriever(memory);
        assertEquals(10, retriever.retrieve("Java", "A").size());
        assertTrue(retriever.retrieve("完全无关词汇", "A").isEmpty());
    }
}
