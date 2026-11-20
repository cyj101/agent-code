package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Map;
import java.util.Scanner;

import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    @TempDir
    Path directory;

    @Test
    void showsBannerHelpAndVersionWithoutKey() {
        String output = run("help\nversion\nexit\n", Map.of());

        assertTrue(output.startsWith("agent-backend v1.0-SNAPSHOT · Java "));
        assertTrue(output.contains("provider=deepseek · key=未配置"));
        assertTrue(output.contains("help      显示帮助"));
        assertTrue(output.contains("version   显示版本"));
        assertTrue(output.contains("exit      退出"));
        assertTrue(output.contains("agent-backend> agent-backend v1.0-SNAPSHOT"));
    }

    @Test
    void hidesConfiguredKeyInBanner() {
        String secret = "sample-private-key-98765";

        String output = run("exit\n", Map.of("DEEPSEEK_API_KEY", secret));

        assertTrue(output.contains("key=****"));
        assertFalse(output.contains(secret));
        assertFalse(output.contains("98765"));
    }

    @Test
    void handlesBlankWhitespaceUnknownCommandsAndEof() {
        String output = run("\n   \nunknown\n  help  \n", Map.of());

        assertEquals(1, output.split("未知命令", -1).length - 1);
        assertTrue(output.contains("显示帮助"));
        assertTrue(output.endsWith("agent-backend> " + System.lineSeparator()));
    }

    @Test
    void exitsImmediatelyWithoutProcessingRemainingInput() {
        String output = run("exit\nunknown\nhelp\n", Map.of());

        assertFalse(output.contains("未知命令"));
        assertFalse(output.contains("显示帮助"));
        assertEquals(1, output.split("agent-backend> ", -1).length - 1);
    }

    @Test
    void emptyInputExitsCleanly() {
        assertTrue(run("", Map.of()).endsWith("agent-backend> " + System.lineSeparator()));
    }

    private String run(String commands, Map<String, String> environment) {
        StringWriter output = new StringWriter();
        try (Scanner input = new Scanner(commands)) {
            Main.run(AgentConfig.load(directory, environment), input, new PrintWriter(output, true));
        }
        return output.toString();
    }
}
