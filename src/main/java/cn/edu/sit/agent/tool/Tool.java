package cn.edu.sit.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

public interface Tool {
    String name();

    String description();

    JsonNode parameters();

    String execute(Map<String, Object> arguments) throws Exception;
}
