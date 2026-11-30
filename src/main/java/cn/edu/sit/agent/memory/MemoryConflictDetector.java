package cn.edu.sit.agent.memory;

import java.util.*;

/**
 * Heuristic candidates, not a semantic contradiction solver.
 */
public final class MemoryConflictDetector
{
    public static double dice(String a, String b)
    {
        Map<String, Integer> left = grams(a), right = grams(b);
        int total = left.values().stream().mapToInt(Integer::intValue).sum() + right.values().stream().mapToInt(Integer::intValue).sum();
        if (total == 0) return 0;
        int common = left.entrySet().stream().mapToInt(e -> Math.min(e.getValue(), right.getOrDefault(e.getKey(), 0))).sum();
        return 2.0 * common / total;
    }

    private static Map<String, Integer> grams(String text)
    {
        int[] points = text.codePoints().toArray();
        Map<String, Integer> grams = new HashMap<>();
        for (int i = 0; i + 1 < points.length; i++) grams.merge(new String(points, i, 2), 1, Integer::sum);
        return grams;
    }

    public boolean possibleConflict(MemoryEntry a, MemoryEntry b)
    {
        if (!MemoryDeduplicator.sameDomain(a, b) || MemoryDeduplicator.duplicate(a, b)) return false;
        String left = MemoryDeduplicator.normalize(a.content()), right = MemoryDeduplicator.normalize(b.content());
        String l = left.replaceAll("\\d+(?:\\.\\d+)*", "\uE000"), r = right.replaceAll("\\d+(?:\\.\\d+)*", "\uE000");
        return l.contains("\uE000") && l.equals(r) || dice(left, right) >= 0.8;
    }
}
