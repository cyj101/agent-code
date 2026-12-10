package cn.edu.sit.agent.cli;

import cn.edu.sit.agent.config.AgentConfig;
import cn.edu.sit.agent.llm.MockClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Scanner;
import static org.junit.jupiter.api.Assertions.*;

class TeamCommandsTest {
    @TempDir Path project;

    @Test
    void offlineTeamReportsFactsReadFromProjectAndHandlesMissingInputs() throws Exception {
        Path pom = Files.writeString(project.resolve("pom.xml"),
                "<project><properties><maven.compiler.release>21</maven.compiler.release></properties></project>");
        Files.createDirectories(project.resolve("src/fixture-package"));

        String completed = run();
        assertTrue(completed.contains("拆出 2 个 Worker 任务"), completed);
        assertTrue(completed.contains("工作者 [read_build]"), completed);
        assertTrue(completed.contains("审查者 [read_structure] 通过"), completed);
        assertTrue(completed.contains("最终报告"), completed);
        assertTrue(completed.contains("编译目标为 Java 21"), completed);
        assertTrue(completed.contains("fixture-package"), completed);
        assertTrue(completed.contains("团队任务全部通过复核"), completed);

        Files.delete(pom);
        String partial = run();
        assertTrue(partial.contains("团队任务部分完成"), partial);
        assertTrue(partial.contains("无法读取 pom.xml"), partial);
        assertTrue(partial.contains("fixture-package"), partial);
    }

    private String run() {
        var output = new StringWriter();
        var config = AgentConfig.load(project, Map.of());
        try (var input = new Scanner("/team 分析这个项目并输出结构报告\nexit\n")) {
            Main.run(config, input, new PrintWriter(output, true), ignored -> new MockClient(0), project);
        }
        return output.toString();
    }
}
