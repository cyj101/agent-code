package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

public final class CreateProjectTool implements Tool
{
    private final PathGuard guard;

    public CreateProjectTool(PathGuard guard)
    {
        this.guard = guard;
    }

    @Override
    public String name()
    {
        return "create_project";
    }

    @Override
    public String description()
    {
        return "在项目内创建最小 java/python/node 项目骨架，不覆盖已有目录、不安装依赖";
    }

    @Override
    public JsonNode parameters()
    {
        return Json.parseUnchecked("""
                {"type":"object","properties":{"name":{"type":"string","minLength":1,"maxLength":80},
                 "type":{"type":"string","enum":["java","python","node"]}},"required":["name","type"],"additionalProperties":false}
                """);
    }

    @Override
    public java.nio.file.Path approvalTarget(Map<String, Object> args) throws ToolException
    {
        String name = (String) args.get("name");
        if (!name.matches("[A-Za-z][A-Za-z0-9_-]{0,79}"))
        {
            throw new IllegalArgumentException("Invalid project name");
        }
        var root = guard.resolveSafe(name);
        if (Files.exists(root))
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "项目目录已存在，不覆盖已有内容");
        }
        return root;
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception
    {
        String name = (String) args.get("name");
        String type = (String) args.get("type");
        // Validate type even when invoked directly rather than via the registry.
        if (!java.util.Set.of("java", "python", "node").contains(type))
        {
            throw new IllegalArgumentException("Invalid type");
        }
        var root = approvalTarget(args);
        Files.createDirectory(root);
        switch (type)
        {
            case "java" ->
            {
                Files.createDirectories(guard.resolveSafe(name + "/src/main/java"));
                Files.createDirectories(guard.resolveSafe(name + "/src/main/resources"));
                Files.createDirectories(guard.resolveSafe(name + "/src/test/java"));
                FileAccess.write(guard, name + "/pom.xml", """
                        <project xmlns="http://maven.apache.org/POM/4.0.0">
                          <modelVersion>4.0.0</modelVersion><groupId>com.example</groupId>
                          <artifactId>%s</artifactId><version>1.0-SNAPSHOT</version>
                          <properties><maven.compiler.release>17</maven.compiler.release>
                          <maven.compiler.source>17</maven.compiler.source><maven.compiler.target>17</maven.compiler.target>
                          <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding></properties>
                        </project>
                        """.formatted(name));
                FileAccess.write(guard, name + "/src/main/java/Main.java",
                        "public class Main { public static void main(String[] args) { System.out.println(\"Hello World\"); } }\n");
            }
            case "python" ->
            {
                FileAccess.write(guard, name + "/main.py", "print(\"Hello World\")\n");
                FileAccess.write(guard, name + "/requirements.txt", "# dependencies\n");
            }
            case "node" ->
            {
                FileAccess.write(guard, name + "/package.json", Json.write(Map.of("name", name.toLowerCase(java.util.Locale.ROOT),
                        "version", "1.0.0", "private", true)) + "\n");
                FileAccess.write(guard, name + "/index.js", "console.log('Hello World');\n");
            }
            default -> throw new IllegalArgumentException("Invalid type");
        }
        Files.writeString(guard.resolveSafe(name + "/.gitignore"), "target/\nnode_modules/\n__pycache__/\n.env\n", StandardCharsets.UTF_8);
        return "项目骨架已创建（" + type + "），未安装依赖";
    }
}
