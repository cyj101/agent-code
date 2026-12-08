package cn.edu.sit.agent.util;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.policy.PolicyException;
import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Shared project scope for live search and indexing.
 */
public final class CodeFiles
{
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Set<String> EXCLUDED_DIRS = Set.of(
            ".git", ".agent", ".idea", ".vscode", ".gradle", ".mvn", ".svn", ".hg",
            ".aws", ".ssh", ".codex", ".agents", "target", "build", "out", "node_modules",
            "dist", "vendor", ".venv", "__pycache__");
    private static final Set<String> PRIVATE_FILES = Set.of(
            ".env", ".npmrc", ".pypirc", "id_rsa", "id_ed25519", "credentials", "secrets.json");

    private CodeFiles()
    {
    }

    public static Path start(PathGuard guard, String path) throws IOException
    {
        Path start = guard.resolveSafe(path);
        if (!Files.exists(start, LinkOption.NOFOLLOW_LINKS))
        {
            throw new NoSuchFileException(path);
        }
        return start;
    }

    public static int walk(PathGuard guard, Path start, Visitor visitor) throws IOException
    {
        int[] unreadable = {0};
        Files.walkFileTree(start, new SimpleFileVisitor<>()
        {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException
            {
                CancellationContext.throwIfCancelled();
                return inScope(guard, dir) && canonical(guard, dir, unreadable)
                        ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException
            {
                CancellationContext.throwIfCancelled();
                if (attrs.isRegularFile() && inScope(guard, file) && canonical(guard, file, unreadable)
                        && !visitor.visit(file, attrs))
                {
                    return FileVisitResult.TERMINATE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure) throws IOException
            {
                CancellationContext.throwIfCancelled();
                if (inScope(guard, file)) unreadable[0]++;
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure)
            {
                if (failure != null) unreadable[0]++;
                return FileVisitResult.CONTINUE;
            }
        });
        return unreadable[0];
    }

    public static String relative(PathGuard guard, Path file)
    {
        return guard.root().relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/");
    }

    /**
     * Returns empty for oversized, binary, or non-UTF-8 content.
     */
    public static Optional<Text> readText(PathGuard guard, Path file) throws IOException
    {
        CancellationContext.throwIfCancelled();
        if (!inScope(guard, file) || !guard.resolveSafe(file.toString()).equals(file))
        {
            throw new IOException("文件读取期间路径发生变化");
        }
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))
        {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) return Optional.empty();
            for (byte value : bytes)
            {
                if (value == 0) return Optional.empty();
            }
            try
            {
                String content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                return Optional.of(new Text(bytes, content));
            } catch (CharacterCodingException malformed)
            {
                return Optional.empty();
            }
        }
    }

    private static boolean canonical(PathGuard guard, Path path, int[] unreadable)
    {
        try
        {
            return guard.resolveSafe(path.toString()).equals(path);
        } catch (PolicyException failure)
        {
            unreadable[0]++;
            return false;
        }
    }

    private static boolean inScope(PathGuard guard, Path path)
    {
        if (path.equals(guard.root())) return true;
        for (Path part : guard.root().relativize(path))
        {
            String name = part.toString().toLowerCase(Locale.ROOT);
            if (EXCLUDED_DIRS.contains(name) || PRIVATE_FILES.contains(name)
                    || name.startsWith(".env.") && !name.equals(".env.example")
                    || name.endsWith(".key") || name.endsWith(".pem") || name.endsWith(".p12"))
            {
                return false;
            }
        }
        return true;
    }

    @FunctionalInterface
    public interface Visitor
    {
        boolean visit(Path file, BasicFileAttributes attributes) throws IOException;
    }

    public record Text(byte[] bytes, String content)
    {
    }
}
