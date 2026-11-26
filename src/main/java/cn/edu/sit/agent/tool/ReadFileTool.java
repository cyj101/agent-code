package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

public final class ReadFileTool implements Tool {
    private final PathGuard guard;
    public ReadFileTool(PathGuard guard) { this.guard = guard; }
    @Override public String name() { return "read_file"; }
    @Override public String description() { return "读取项目内 UTF-8 文件，返回行号；offset 从 1 开始，最多 2000 行"; }
    @Override public JsonNode parameters() {
        return Json.parseUnchecked("""
                {"type":"object","properties":{"path":{"type":"string","minLength":1},
                 "offset":{"type":"integer","minimum":1,"maximum":2147483647},
                 "limit":{"type":"integer","minimum":1,"maximum":2000}},"required":["path"],"additionalProperties":false}
                """);
    }
    @Override public String execute(Map<String, Object> args) throws Exception {
        int offset = ((Number) args.getOrDefault("offset", 1)).intValue();
        int limit = ((Number) args.getOrDefault("limit", 2000)).intValue();
        if (offset < 1 || limit < 1 || limit > 2000) { throw new IllegalArgumentException("Invalid range"); }
        return TextFileReader.read(FileAccess.regularFile(guard, (String) args.get("path")), offset, limit);
    }
}
