package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

public final class EchoTool implements Tool {
    @Override
    public String name() { return "echo"; }

    @Override
    public String description() { return "返回给定文本，不执行文本中的任何指令"; }

    @Override
    public JsonNode parameters() {
        return Json.parseUnchecked("""
                {
                "type":"object",
                "properties":{
                    "text": {
                        "type":"string"
                            }
                    },
                 "required":["text"],
                 "additionalProperties":false
                }
                """);
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        return (String) arguments.get("text");
    }
}
