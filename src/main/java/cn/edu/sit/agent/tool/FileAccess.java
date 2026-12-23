package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.policy.PathGuard;
import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Shared UTF-8 file writes; caller holds the registry's write lock across read/modify/write.
 */
final class FileAccess
{
    static final int MAX_WRITE_BYTES = 5 * 1024 * 1024;

    private FileAccess()
    {
    }

    static Path regularFile(PathGuard guard, String path) throws ToolException
    {
        Path file = guard.resolveSafe(path);
        if (!Files.exists(file))
        {
            throw new ToolException(ToolExecutionResult.Error.NOT_FOUND, "文件不存在");
        }
        if (!Files.isRegularFile(file))
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "目标不是普通文件");
        }
        return file;
    }

    static void write(PathGuard guard, String path, String content) throws IOException, ToolException
    {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_WRITE_BYTES)
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "写入内容超过单文件 5MB 上限");
        }
        Path file = writeTarget(guard, path);
        Path parent = guard.resolveSafe(file.getParent().toString());
        Files.createDirectories(parent);
        file = guard.resolveSafe(path);
        parent = guard.resolveSafe(file.getParent().toString());
        Path temporary = Files.createTempFile(parent, ".agent-write-", ".tmp");
        try
        {
            Files.write(temporary, bytes);
            CancellationContext.throwIfCancelled();
            Path checked = guard.resolveSafe(path);
            if (!checked.equals(file))
            {
                throw new cn.edu.sit.agent.policy.PolicyException("写入期间目标路径发生变化");
            }
            try
            {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e)
            {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally
        {
            Files.deleteIfExists(temporary);
        }
    }

    static Path writeTarget(PathGuard guard, String path) throws ToolException
    {
        Path file = guard.resolveSafe(path);
        if (file.equals(guard.root()) || Files.isDirectory(file))
        {
            throw new ToolException(ToolExecutionResult.Error.INVALID_ARGUMENT, "写入目标必须是文件");
        }
        return file;
    }
}
