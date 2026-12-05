package dev.burmalda.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SessionWorkspacesTest {
    @TempDir Path temporary;

    @Test
    void sameSessionKeepsFilesAndOtherSessionsHaveDifferentDirectories() throws Exception {
        var workspaces = new SessionWorkspaces(temporary.resolve("sessions"));
        UUID firstId = UUID.randomUUID();
        Path first = workspaces.resolve(firstId);
        Files.writeString(first.resolve("note.txt"), "remember");

        assertEquals(first, workspaces.resolve(firstId));
        assertEquals("remember", Files.readString(workspaces.resolve(firstId).resolve("note.txt")));
        assertFalse(Files.exists(workspaces.resolve(UUID.randomUUID()).resolve("note.txt")));
    }

    @Test
    void refusesAFileInPlaceOfTheSessionDirectory() throws Exception {
        UUID session = UUID.randomUUID();
        Files.writeString(temporary.resolve(session.toString()), "not a directory");

        assertThrows(IOException.class, () -> new SessionWorkspaces(temporary).resolve(session));
    }

    @Test
    void rejectsSymlinkToAnotherSessionOrOutsideRoot() throws Exception {
        assumeTrue(Files.getFileStore(temporary).supportsFileAttributeView("posix"),
                "Symlink creation on Windows requires a separate privilege");
        UUID session = UUID.randomUUID();
        Path other = Files.createDirectory(temporary.resolve(UUID.randomUUID().toString()));
        Files.createSymbolicLink(temporary.resolve(session.toString()), other);

        assertThrows(IOException.class, () -> new SessionWorkspaces(temporary).resolve(session));
    }

    @Test
    void posixParentProtectsContainerWritableSessionDirectories() throws Exception {
        assumeTrue(Files.getFileStore(temporary).supportsFileAttributeView("posix"));
        Path root = temporary.resolve("private");

        Path session = new SessionWorkspaces(root).resolve(UUID.randomUUID());

        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(root));
        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(session));
        int uid = ((Number) Files.getAttribute(session, "unix:uid")).intValue();
        int gid = ((Number) Files.getAttribute(session, "unix:gid")).intValue();
        assertTrue(uid > 0);
        assertEquals(uid + ":" + gid, SessionWorkspaces.containerUser(session));
        int ownerUid = ((Number) Files.getAttribute(root, "unix:uid")).intValue();
        assertEquals(ownerUid == 0 ? 10001 : ownerUid, uid);
    }
}
