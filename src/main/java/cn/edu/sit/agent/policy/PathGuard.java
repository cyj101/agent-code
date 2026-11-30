package cn.edu.sit.agent.policy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** File-tool boundary, not process isolation. Existing links are resolved before '..'. */
public final class PathGuard {
    private final Path declaredRoot;
    private final Path root;

    public PathGuard(Path projectRoot) {
        if (projectRoot == null) { throw new IllegalArgumentException("Project root is required"); }
        declaredRoot = projectRoot.toAbsolutePath().normalize();
        try {
            root = declaredRoot.toRealPath();
            if (!Files.isDirectory(root)) { throw new PolicyException("项目根目录不是目录"); }
        } catch (IOException e) {
            throw new PolicyException("无法解析项目根目录");
        }
    }

    public Path root() { return root; }

    public Path resolveSafe(String input) {
        if (input == null || input.isBlank()) { throw new PolicyException("路径不能为空"); }
        try {
            if (input.startsWith("\\\\?\\") || input.startsWith("\\\\.\\")) {
                throw new PolicyException("不支持设备路径");
            }
            Path raw = Path.of(input);
            Path relative;
            if (raw.isAbsolute()) {
                if (raw.startsWith(declaredRoot)) {
                    relative = suffix(raw, declaredRoot);
                } else if (raw.startsWith(root)) {
                    relative = suffix(raw, root);
                } else {
                    throw new PolicyException("路径越界：目标不在项目根目录内");
                }
            } else {
                if (raw.getRoot() != null) { throw new PolicyException("不支持不完整的绝对路径"); }
                relative = raw;
            }
            Path current = root;
            for (Path segment : relative) {
                String part = segment.toString();
                if (part.isEmpty() || ".".equals(part)) { continue; }
                if ("\\".equals(root.getFileSystem().getSeparator()) && !"..".equals(part)
                        && (part.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?")
                        || part.endsWith(".") || part.endsWith(" "))) {
                    throw new PolicyException("不支持 Windows 设备名称或有歧义的路径段");
                }
                current = "..".equals(part) ? current.getParent() : current.resolve(segment);
                if (current == null || !current.startsWith(root)) {
                    throw new PolicyException("路径越界：不允许跳出项目根目录");
                }
                try {
                    // One metadata read avoids exists=false/notExists=false when another thread creates the path in between.
                    Files.readAttributes(current, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (java.nio.file.NoSuchFileException missing) {
                    continue;
                }
                current = current.toRealPath();
                if (!current.startsWith(root)) { throw new PolicyException("路径越界：链接指向项目外部"); }
            }
            return current.normalize();
        } catch (InvalidPathException e) {
            throw new PolicyException("路径格式无效");
        } catch (IOException e) {
            throw new PolicyException("无法解析目标真实路径，已拒绝访问");
        }
    }

    private static Path suffix(Path target, Path prefix) {
        // Path.relativize may normalize '..' first on some providers. Keep raw segments.
        return target.getNameCount() == prefix.getNameCount() ? Path.of("")
                : target.subpath(prefix.getNameCount(), target.getNameCount());
    }
}
