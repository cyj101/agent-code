package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

public final class WriteFileTool implements Tool
{
    private final PathGuard guard;

    public WriteFileTool(PathGuard guard)
    {
        this.guard = guard;
    }

    @Override
    public String name()
    {
        return "write_file";
    }

    @Override
    public String description()
    {
        return "创建或覆盖项目内 UTF-8 文件，单文件上限 5MB";
    }

    @Override
    public JsonNode parameters()
    {
        return Json.parseUnchecked("""
                {"type":"object","properties":{"path":{"type":"string","minLength":1},"content":{"type":"string"}},
                 "required":["path","content"],"additionalProperties":false}
                """);
    }

    @Override
    public java.nio.file.Path approvalTarget(Map<String, Object> args) throws ToolException
    {
        return FileAccess.writeTarget(guard, (String) args.get("path"));
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception
    {
        FileAccess.write(guard, (String) args.get("path"), (String) args.get("content"));
        return "文件写入完成";
    }
}
