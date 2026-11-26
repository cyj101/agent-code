package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.util.Json;
import cn.edu.sit.agent.policy.PathGuard;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/** Lists direct entries without following their links or reading file contents. */
public final class ListDirTool implements Tool {
    private final PathGuard guard;

    public ListDirTool(Path root) {
        this(new PathGuard(Objects.requireNonNull(root)));
    }
    public ListDirTool(PathGuard guard) { this.guard = Objects.requireNonNull(guard); }

    @Override
    public String name() { return "list_dir"; }

    @Override
    public String description() { return "列出项目内安全目录的直接条目名称，不递归"; }

    @Override
    public JsonNode parameters() {
        return Json.parseUnchecked("""
                {
                    "type":"object",
                    "properties":{
                        "path":{
                            "type":"string"
                        }
                    },
                    "required":["path"],
                    "additionalProperties":false
                }
                """);
    }

    @Override
    public String execute(Map<String, Object> arguments) throws IOException {
        Path directory = guard.resolveSafe((String) arguments.get("path"));
        try (var paths = Files.list(directory)) {
            return Json.write(paths.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }
}
