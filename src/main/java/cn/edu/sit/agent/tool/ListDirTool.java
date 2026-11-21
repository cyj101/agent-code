package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/** Phase-02 demonstration: names in the fixed project root only, never arbitrary paths. */
public final class ListDirTool implements Tool {
    private final Path root;

    public ListDirTool(Path root) {
        this.root = Objects.requireNonNull(root).toAbsolutePath().normalize();
    }

    @Override
    public String name() { return "list_dir"; }

    @Override
    public String description() { return "列出项目根目录的直接条目名称，path 必须为 ."; }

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
        if (!".".equals(arguments.get("path"))) {
            throw new IllegalArgumentException("Only the fixed project root is supported");
        }
        try (var paths = Files.list(root)) {
            return Json.write(paths.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }
}
