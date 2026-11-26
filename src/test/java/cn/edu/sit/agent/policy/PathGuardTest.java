package cn.edu.sit.agent.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PathGuardTest {
    @TempDir Path root;
    @TempDir Path outside;

    @Test
    void allowsExistingAndFuturePathsInsideRealRoot() throws Exception {
        Files.createDirectories(root.resolve("src"));
        PathGuard guard = new PathGuard(root);
        assertEquals(root.toRealPath(), guard.resolveSafe("."));
        assertEquals(root.toRealPath().resolve("nested/new.txt"), guard.resolveSafe("nested/new.txt"));
        assertEquals(root.toRealPath().resolve("src"), guard.resolveSafe(root.resolve("src").toString()));
        assertEquals(root.toRealPath().resolve("new.txt"), guard.resolveSafe("src/../new.txt"));
    }

    @Test
    void rejectsAbsoluteTraversalDeviceAndInvalidPaths() {
        PathGuard guard = new PathGuard(root);
        for (String path : new String[] {"..", "../outside.txt", "a/../../outside", outside.toString(), "", " ", "bad\0name",
                "\\\\?\\C:\\device", "\\\\.\\NUL"}) {
            assertThrows(PolicyException.class, () -> guard.resolveSafe(path), path);
        }
        assertThrows(PolicyException.class, () -> guard.resolveSafe(null));
        assertThrows(PolicyException.class, () -> new PathGuard(root.resolve("missing-root")));
    }

    @Test
    void rejectsSymlinkEscapeIncludingFutureFilesAndDotDot() throws Exception {
        link(root.resolve("escape"), outside);
        PathGuard guard = new PathGuard(root);
        assertThrows(PolicyException.class, () -> guard.resolveSafe("escape/new/child.txt"));
        assertThrows(PolicyException.class, () -> guard.resolveSafe("escape/../inside.txt"));
        assertThrows(PolicyException.class, () -> guard.resolveSafe(root.resolve("escape/../inside.txt").toString()));
    }

    @Test
    void acceptsInternalLinksAndRootAlias() throws Exception {
        Files.createDirectory(root.resolve("real"));
        link(root.resolve("alias"), root.resolve("real"));
        assertEquals(root.toRealPath().resolve("real/new.txt"), new PathGuard(root).resolveSafe("alias/new.txt"));
        link(outside.resolve("root-alias"), root);
        PathGuard alias = new PathGuard(outside.resolve("root-alias"));
        assertEquals(root.toRealPath().resolve("real"), alias.resolveSafe("real"));
    }

    @Test
    void danglingLinkFailsClosed() throws Exception {
        link(root.resolve("dangling"), outside.resolve("missing"));
        assertThrows(PolicyException.class, () -> new PathGuard(root).resolveSafe("dangling/new.txt"));
    }

    @Test
    void windowsDeviceNamesAndAmbiguousSegmentsAreRejected() {
        assumeTrue("\\".equals(root.getFileSystem().getSeparator()), "Windows-specific path policy");
        PathGuard guard = new PathGuard(root);
        for (String path : new String[] {"NUL", "CON.txt", "nested/COM1", "file.", "file "}) {
            assertThrows(PolicyException.class, () -> guard.resolveSafe(path));
        }
    }

    private static void link(Path link, Path target) throws IOException {
        try { Files.createSymbolicLink(link, target); }
        catch (IOException | UnsupportedOperationException | SecurityException e) {
            assumeTrue(false, "Symbolic links unavailable: " + e.getClass().getSimpleName());
        }
    }
}
