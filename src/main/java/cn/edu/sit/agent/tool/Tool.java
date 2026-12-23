package cn.edu.sit.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.util.Map;

public interface Tool
{
    String name();

    String description();

    JsonNode parameters();

    /**
     * Resolve the approval target without changing project state.
     */
    default Path approvalTarget(Map<String, Object> arguments) throws ToolException
    {
        return null;
    }

    /**
     * Whether an interrupted invocation can leave unconfirmed state changes.
     */
    default boolean mayChangeState()
    {
        return true;
    }

    String execute(Map<String, Object> arguments) throws Exception;
}
