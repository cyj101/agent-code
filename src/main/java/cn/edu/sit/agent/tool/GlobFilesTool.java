package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.CodeFiles;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.Map;

final class GlobFilesTool implements Tool
{
    private final PathGuard guard;

    GlobFilesTool(PathGuard guard)
    {
        this.guard = guard;
    }

    @Override
    public String name()
    {
        return "glob_files";
    }

    @Override
    public String description()
    {
        return "实时按 glob 查找项目内文件，例如 **/*Service.java。";
    }

    @Override
    public JsonNode parameters()
    {
        return Json.parseUnchecked("""
                {
                    "type":"object",
                    "properties":
                        {
                            "pattern":
                                {   "type":"string",
                                    "minLength":1,
                                    "maxLength":512
                                },
                            "path":
                                {
                                    "type":"string"
                                },
                            "max_results":
                                {
                                    "type":"integer",
                                    "minimum":1,
                                    "maximum":200
                                }
                        },
                    "required":["pattern"],
                    "additionalProperties":false
                }
                """);
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception
    {
        var matcher = CodeSearchEngine.glob(guard.root(), (String) args.get("pattern"));
        int limit = ((Number) args.getOrDefault("max_results", 50)).intValue();
        var paths = new ArrayList<String>();
        try
        {
            var root = CodeFiles.start(guard, (String) args.getOrDefault("path", "."));
            int unreadable = CodeFiles.walk(guard, root, (file, attrs) ->
            {
                if (matcher.matches(guard.root().relativize(file))) paths.add(CodeFiles.relative(guard, file));
                return paths.size() <= limit;
            });
            boolean partial = paths.size() > limit || unreadable > 0;
            if (paths.size() > limit) paths.remove(paths.size() - 1);
            paths.sort(String::compareTo);
            return Json.write(Map.of("paths", paths, "partial", partial));
        } catch (NoSuchFileException missing)
        {
            throw new ToolException(ToolExecutionResult.Error.NOT_FOUND, "搜索起始路径不存在");
        }
    }
}
