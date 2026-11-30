package cn.edu.sit.agent.memory;

import java.io.IOException;
import java.util.*;

public final class LongTermMemory
{
    public enum Status
    {STORED, DUPLICATE, POSSIBLE_CONFLICT}

    public record WriteResult(Status status, MemoryEntry entry, List<MemoryEntry> conflicts)
    {
        public WriteResult
        {
            conflicts = List.copyOf(conflicts);
        }
    }

    private final LongTermMemoryFile file;
    private final MemoryConflictDetector conflicts = new MemoryConflictDetector();

    public LongTermMemory(StoragePaths paths) throws IOException
    {
        file = new LongTermMemoryFile(paths);
    }

    public WriteResult save(MemoryEntry incoming) throws IOException
    {
        return file.transaction(entries ->
        {
            for (MemoryEntry existing : entries)
            {
                if (MemoryDeduplicator.duplicate(existing, incoming))
                {
                    // An explicit save can promote an exact automatic candidate; an automatic duplicate cannot demote it.
                    if (existing.candidate() && !incoming.candidate())
                    {
                        entries.remove(existing);
                        entries.add(incoming);
                        return new LongTermMemoryFile.Update<>(new WriteResult(Status.STORED, incoming, List.of()), true);
                    }
                    return new LongTermMemoryFile.Update<>(new WriteResult(Status.DUPLICATE, existing, List.of()), false);
                }
            }
            List<MemoryEntry> possible = entries.stream().filter(existing -> incoming.candidate() || !existing.candidate())
                    .filter(existing -> conflicts.possibleConflict(existing, incoming)).toList();
            if (!possible.isEmpty())
                return new LongTermMemoryFile.Update<>(new WriteResult(Status.POSSIBLE_CONFLICT, incoming, possible), false);
            entries.add(incoming);
            return new LongTermMemoryFile.Update<>(new WriteResult(Status.STORED, incoming, List.of()), true);
        });
    }

    public List<MemoryEntry> all(String project) throws IOException
    {
        return file.transaction(entries -> new LongTermMemoryFile.Update<>(entries.stream().filter(entry -> entry.visible(project)).toList(), false));
    }
}
