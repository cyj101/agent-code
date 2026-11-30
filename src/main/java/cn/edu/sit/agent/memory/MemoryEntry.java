package cn.edu.sit.agent.memory;

import java.util.*;

/**
 * Source and verification are data, never execution permissions.
 */
public record MemoryEntry(String id, String content, String type, String scope, String project,
                          String source, String verification, long timestamp)
{
    public MemoryEntry
    {
        if (id == null || id.isBlank() || content == null || content.isBlank() || content.length() > 2000
                || !"FACT".equals(type) || !Set.of("project", "global").contains(scope)
                || project == null || scope.equals("project") && project.isBlank()
                || !Set.of("explicit", "auto_extracted").contains(source)
                || !Set.of("user_supplied", "unverified").contains(verification)
                || source.equals("auto_extracted") && !verification.equals("unverified") || timestamp < 0)
        {
            throw new IllegalArgumentException("记忆格式无效");
        }
        if (scope.equals("global")) project = "";
    }

    public static MemoryEntry fact(String text, String scope, String project, boolean automatic)
    {
        return new MemoryEntry(UUID.randomUUID().toString(), text.strip(), "FACT", scope, project,
                automatic ? "auto_extracted" : "explicit", automatic ? "unverified" : "user_supplied", System.currentTimeMillis());
    }

    public boolean visible(String key)
    {
        return scope.equals("global") || project.equals(key);
    }

    public boolean candidate()
    {
        return source.equals("auto_extracted") || verification.equals("unverified");
    }
}
