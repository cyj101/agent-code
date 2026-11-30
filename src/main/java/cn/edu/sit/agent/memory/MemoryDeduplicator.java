package cn.edu.sit.agent.memory;

import java.text.Normalizer;
import java.util.Locale;

public final class MemoryDeduplicator
{
    private MemoryDeduplicator()
    {
    }

    public static String normalize(String text)
    {
        // Keep dots, code symbols and minus signs: C++, C and versions must remain distinct.
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+", "").replaceAll("[，。；、]", "");
    }

    public static boolean sameDomain(MemoryEntry a, MemoryEntry b)
    {
        return a.type().equals(b.type()) && a.scope().equals(b.scope()) && a.project().equals(b.project());
    }

    public static boolean duplicate(MemoryEntry a, MemoryEntry b)
    {
        return sameDomain(a, b) && normalize(a.content()).equals(normalize(b.content()));
    }
}
