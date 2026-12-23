package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class EditFileTool implements Tool
{
    private final PathGuard guard;

    public EditFileTool(PathGuard guard)
    {
        this.guard = guard;
    }

    @Override
    public String name()
    {
        return "edit_file";
    }

    @Override
    public String description()
    {
        return "精确定位替换项目文件；默认唯一匹配，支持归一化和行号前缀容错，保留换行";
    }

    @Override
    public JsonNode parameters()
    {
        return Json.parseUnchecked("""
                {"type":"object","properties":{"path":{"type":"string","minLength":1},
                 "old_text":{"type":"string","minLength":1},"new_text":{"type":"string"},"replace_all":{"type":"boolean"}},
                 "required":["path","old_text","new_text"],"additionalProperties":false}
                """);
    }

    @Override
    public Path approvalTarget(Map<String, Object> args) throws ToolException
    {
        return FileAccess.regularFile(guard, (String) args.get("path"));
    }

    @Override
    public String execute(Map<String, Object> args) throws Exception
    {
        String path = (String) args.get("path");
        Path file = approvalTarget(args);
        if (Files.size(file) > FileAccess.MAX_WRITE_BYTES)
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "编辑文件超过 5MB 上限");
        }
        String original = Files.readString(file, StandardCharsets.UTF_8);
        String oldText = (String) args.get("old_text");
        String newText = (String) args.get("new_text");
        TextEditMatcher.Result result;
        try
        {
            result = TextEditMatcher.apply(original, oldText, newText, (boolean) args.getOrDefault("replace_all", false));
        } catch (TextEditMatcher.EditException e)
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, e.getMessage());
        }
        FileAccess.write(guard, path, result.content());
        return "编辑完成：" + result.replacements() + " 处，匹配方式=" + result.mode() + "\n@@ 行 " + result.firstLine()
                + " @@\n-" + preview(oldText).replace("\n", "\n-") + "\n+" + preview(newText).replace("\n", "\n+");
    }

    private static String preview(String text)
    {
        return text.length() <= 2000 ? text : text.substring(0, 2000) + "...(diff 预览截断)";
    }
}
