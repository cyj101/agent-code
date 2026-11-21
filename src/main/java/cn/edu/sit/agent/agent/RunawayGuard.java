package cn.edu.sit.agent.agent;

import cn.edu.sit.agent.tool.ToolExecutionResult;
import cn.edu.sit.agent.util.Json;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** One observation is one model tool batch, even if that batch repeats a call. */
public final class RunawayGuard {
    private final int remindAfter;
    private final int stopAfter;
    private Map<String, Integer> actions = Map.of();
    private Map<String, Integer> errors = Map.of();
    private boolean reminded;

    public RunawayGuard() { this(3, 5); }

    public RunawayGuard(int remindAfter, int stopAfter) {
        if (remindAfter < 3 || stopAfter <= remindAfter) {
            throw new IllegalArgumentException("Stop threshold must exceed reminder threshold >= 3");
        }
        this.remindAfter = remindAfter;
        this.stopAfter = stopAfter;
    }

    public Decision observe(List<ToolExecutionResult> results) {
        Set<String> currentActions = new HashSet<>();
        Set<String> currentErrors = new HashSet<>();
        for (ToolExecutionResult result : results) {
            if (result.error() == ToolExecutionResult.Error.CANCELLED
                    || result.error() == ToolExecutionResult.Error.NOT_EXECUTED) {
                continue;
            }
            currentActions.add(actionKey(result.name(), result.argumentsJson()));
            if (!result.successful()) {
                currentErrors.add(result.error().name());
            }
        }
        actions = advance(actions, currentActions);
        errors = advance(errors, currentErrors);
        int streak = java.util.stream.Stream.concat(actions.values().stream(), errors.values().stream())
                .mapToInt(Integer::intValue).max().orElse(0);
        String reminder = null;
        if (!reminded && streak >= remindAfter) {
            reminded = true;
            reminder = "[runaway guard] 同一动作或同类错误已连续出现 " + remindAfter
                    + " 步，请改变策略，不要原样重复。此提醒只适用于本次任务，不得保存为长期规则。";
        }
        return new Decision(reminder, streak >= stopAfter);
    }

    private Map<String, Integer> advance(Map<String, Integer> previous, Set<String> current) {
        Map<String, Integer> next = new HashMap<>();
        for (String key : current) {
            next.put(key, Math.min(stopAfter, previous.getOrDefault(key, 0) + 1));
        }
        return next;
    }

    private static String actionKey(String name, String arguments) {
        String canonical = arguments.strip();
        try {
            canonical = Json.write(canonicalize(Json.parse(arguments)));
        } catch (IOException ignored) {
            // Invalid arguments still have a stable repeat signature.
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((name + "\0" + canonical).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static Object canonicalize(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isObject()) {
            Map<String, Object> sorted = new TreeMap<>();
            node.fields().forEachRemaining(field -> sorted.put(field.getKey(), canonicalize(field.getValue())));
            return sorted;
        }
        if (node.isArray()) {
            List<Object> values = new ArrayList<>();
            node.forEach(item -> values.add(canonicalize(item)));
            return values;
        }
        return node;
    }

    public record Decision(String reminder, boolean forceFinalization) { }
}
