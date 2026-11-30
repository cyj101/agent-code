package cn.edu.sit.agent.memory;

import cn.edu.sit.agent.policy.PathGuard;

import java.io.IOException;
import java.nio.file.*;

/**
 * Dedicated application-data root; unrelated to the project tool registry.
 */
public final class StoragePaths
{
    private final PathGuard guard;

    public StoragePaths(Path root) throws IOException
    {
        if (Files.isSymbolicLink(root)) throw new IOException("应用数据根目录不能是符号链接");
        Files.createDirectories(root);
        guard = new PathGuard(root);
    }

    public static Path defaultRoot()
    {
        return Path.of(System.getProperty("agent.home", Path.of(System.getProperty("user.home"), ".agent").toString()));
    }

    public Path resolve(String relative)
    {
        return guard.resolveSafe(relative);
    }

    public Path directory(String relative) throws IOException
    {
        Path path = resolve(relative);
        Files.createDirectories(path);
        return resolve(relative);
    }
}
