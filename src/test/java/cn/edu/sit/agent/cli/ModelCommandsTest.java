package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.config.ModelConfigStore;
import cn.edu.sit.agent.util.Json;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ModelCommandsTest {
    @TempDir Path project;
    @TempDir Path data;

    @Test void refreshAndSwitchRouteNextRequestAndRestoreTheChoiceOnRestart() throws Exception {
        try (var server = new MockWebServer()) {
            var config = AgentConfig.load(project, Map.of("GLM_API_KEY", "sample-glm-key",
                    "GLM_BASE_URL", server.url("/api/v4/").toString()));
            server.enqueue(new MockResponse().setBody("""
                    {"data":[{"id":"custom-model"},{"id":"glm-5.3-flash"},{"id":"custom-model"}]}
                    """));
            server.enqueue(sse("reply from the selected model"));
            server.enqueue(sse("[]")); // The REPL extracts memory candidates after a successful task.
            String output = run(config, """
                    /model list
                    /model refresh glm
                    /model glm custom-model
                    /model
                    check the selected model
                    exit
                    """);
            assertTrue(output.contains("glm-5.3-flash"), output);
            assertTrue(output.contains("已刷新 glm，新增 1 个模型"), output);
            assertTrue(output.contains("当前 provider=glm, model=custom-model"), output);
            assertTrue(output.contains("reply from the selected model"), output);

            var list = server.takeRequest(3, TimeUnit.SECONDS);
            assertNotNull(list);
            assertEquals("GET", list.getMethod());
            assertEquals("/api/v4/models", list.getPath());
            assertEquals("Bearer sample-glm-key", list.getHeader("Authorization"));
            var chat = server.takeRequest(3, TimeUnit.SECONDS);
            assertNotNull(chat);
            assertEquals("POST", chat.getMethod());
            assertEquals("/api/v4/chat/completions", chat.getPath());
            assertEquals("custom-model", Json.parse(chat.getBody().readUtf8()).path("model").asText());
            assertTrue(run(config, "/model\nexit\n").contains("当前 provider=glm, model=custom-model"));
            assertFalse(Files.readString(data.resolve("config.json")).contains("sample-glm-key"));
        }
    }

    @Test void failedRefreshKeepsDirectorySelectionAndPriorSession() throws Exception {
        try (var server = new MockWebServer()) {
            var config = AgentConfig.load(project, Map.of("GLM_API_KEY", "sample-key",
                    "GLM_BASE_URL", server.url("/").toString()));
            String first = run(config, "/model add glm my-model\nold session text\n/resume\n/model glm my-model\nexit\n");
            String marker = "当前会话：";
            assertTrue(first.contains(marker), first);
            int start = first.indexOf(marker) + marker.length();
            String session = first.substring(start, first.indexOf(System.lineSeparator(), start));
            var store = new ModelConfigStore(data);
            var before = store.read();
            server.enqueue(new MockResponse().setBody("""
                    {"data":[{"id":"would-be-new"},{"missing-id":true}]}
                    """));
            String output = run(config, "/model refresh glm\n/model kimi\n/model\n/resume " + session + "\nexit\n");
            assertTrue(output.contains("模型列表包含无效 ID"), output);
            assertTrue(output.contains("未配置 API Key"), output);
            assertTrue(output.contains("当前 provider=glm, model=my-model"), output);
            assertTrue(output.contains("已恢复上下文"), output);
            assertEquals(before, store.read());
            assertEquals(1, server.getRequestCount());
        }
    }

    @Test void failedPersistenceLeavesTheActiveClientUnchanged() throws Exception {
        Files.writeString(data.resolve("config.json"), "{damage");
        var config = AgentConfig.load(project, Map.of("GLM_API_KEY", "test-key"));
        String output = run(config, "/model glm\n/model\nexit\n");
        assertTrue(output.contains("模型配置保存失败"), output);
        assertTrue(output.contains("当前 provider=mock, model=mock-default"), output);
        assertEquals("{damage", Files.readString(data.resolve("config.json")));
    }

    private String run(AgentConfig config, String commands) {
        var output = new StringWriter();
        try (var input = new Scanner(commands)) {
            Main.run(config, input, new PrintWriter(output, true), null, project, data);
        }
        return output.toString();
    }

    private static MockResponse sse(String text) throws Exception {
        String chunk = Json.write(Map.of("choices", List.of(Map.of("index", 0,
                "delta", Map.of("content", text), "finish_reason", "stop"))));
        return new MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: " + chunk + "\n\ndata: [DONE]\n\n");
    }
}
