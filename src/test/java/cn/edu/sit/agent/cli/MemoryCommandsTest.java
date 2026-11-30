package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.llm.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MemoryCommandsTest {
    @TempDir Path directory;
    private String run(String commands) {
        var config = AgentConfig.load(directory, Map.of()); var text = new StringWriter();
        try (Scanner input = new Scanner(commands)) {
            Main.run(config, input, new PrintWriter(text, true), p -> new MockClient(0), directory, directory.resolve("application-data"));
        }
        return text.toString();
    }
    @Test void saveClearQueryAndRestartActuallyUsePersistedInjectedFact() {
        String text = run("/save JDK 是 17\n/memory\n/context\n/clear\n项目用哪个 JDK？\nexit\n");
        assertTrue(text.contains("已保存记忆（project 作用域）"), text);
        assertTrue(text.contains("清理阈值"), text); assertTrue(text.contains("JSONL 历史记录仍保留"), text);
        assertTrue(text.contains("依据用户显式保存的长期记忆：JDK 是 17"), text);
        assertTrue(run("项目用哪个 JDK？\nexit\n").contains("依据用户显式保存的长期记忆：JDK 是 17"));
    }
    @Test void conflictsAndDuplicatesDoNotClaimSuccessfulWrites() {
        String text = run("/save JDK 是 17\n/save jdk是17\n/save JDK 是 21\nexit\n");
        assertEquals(1, text.split("已保存记忆", -1).length - 1); assertTrue(text.contains("未重复保存")); assertTrue(text.contains("疑似冲突"));
    }
    @Test void compactShowsRealReductionAndResumeListsPreviousSessions() {
        String longText = "echo " + "context-".repeat(130);
        String text = run(longText + "\n" + longText + "\n" + longText + "\n/compact\n/context\nexit\n");
        assertTrue(text.contains("已压缩上下文"), text);
        String sessions = run("/resume\nexit\n"); assertTrue(sessions.contains("当前项目可恢复会话"), sessions);
        assertTrue(sessions.matches("(?s).*[a-f0-9-]{36}.*"));
    }
    @Test void saveGlobalAndMalformedCommandsAreExplicit() {
        String text = run("/save\n/save --global JDK 偏好 17\n/memory bad\n/resume ../../outside\nexit\n");
        assertTrue(text.contains("用法：/save")); assertTrue(text.contains("已保存记忆（global 作用域）"));
        assertTrue(text.contains("用法：/memory")); assertTrue(text.contains("会话 ID 格式无效"));
    }
}
