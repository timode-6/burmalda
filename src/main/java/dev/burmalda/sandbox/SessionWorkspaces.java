package dev.burmalda.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.UUID;

/** Maps service-issued UUIDs to persistent, separate workspace directories. */
final class SessionWorkspaces {
    private static final String PRIVATE_DIRECTORY_PERMISSIONS = "rwx------";
    private static final String UNIX_UID = "unix:uid";
    private static final String UNIX_GID = "unix:gid";
    private final Path configuredRoot;

    SessionWorkspaces(Path root) {
        configuredRoot = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
    }

    Path resolve(UUID sessionId) throws IOException {
        Objects.requireNonNull(sessionId, "sessionId");
        Files.createDirectories(configuredRoot);
        Path root = configuredRoot.toRealPath();

        if (Files.getFileStore(root).supportsFileAttributeView("posix")) {
            // The private parent protects writable children from other host users.
            Files.setPosixFilePermissions(root, PosixFilePermissions.fromString(PRIVATE_DIRECTORY_PERMISSIONS));
        }

        Path directory = root.resolve(sessionId.toString());

        if (Files.isSymbolicLink(directory)) throw new IOException("Session workspace must not be a symlink");

        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString(PRIVATE_DIRECTORY_PERMISSIONS)));
            } catch (UnsupportedOperationException e) {
                // Docker Desktop uses Windows ACLs, not POSIX ownership.
                Files.createDirectories(directory);
            } catch (java.nio.file.FileAlreadyExistsException e) {
                // A concurrent first access can create the same session directory.
            }
        }

        Path resolved = directory.toRealPath();

        if (Files.isSymbolicLink(directory) || !resolved.equals(directory) || !resolved.startsWith(root)
                || !Files.isDirectory(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid session workspace");
        }

        if (resolved.toString().contains(",")) {
            throw new IOException("Workspace path cannot contain commas in a Docker bind mount");
        }

        securePosixDirectory(resolved, root);
        return resolved;
    }

    /** Match the host owner on Linux so both the service and container can edit the same files. */
    static String containerUser(Path directory) throws IOException {
        try {
            int uid = ((Number) Files.getAttribute(directory, UNIX_UID, LinkOption.NOFOLLOW_LINKS)).intValue();
            int gid = ((Number) Files.getAttribute(directory, UNIX_GID, LinkOption.NOFOLLOW_LINKS)).intValue();
            return uid > 0 ? uid + ":" + gid : "10001:10001";
        } catch (UnsupportedOperationException e) {
            // Docker Desktop translates Windows ACLs; there is no host Unix owner to match.
            return "10001:10001";
        }
    }

    private static void securePosixDirectory(Path directory, Path root) throws IOException {
        if (!Files.getFileStore(directory).supportsFileAttributeView("posix")) return;
        int serviceUid = ((Number) Files.getAttribute(root, UNIX_UID)).intValue();
        if (serviceUid == 0) {
            // Even when the service runs as root, agent commands must remain non-root.
            Files.setAttribute(directory, UNIX_UID, 10001, LinkOption.NOFOLLOW_LINKS);
            Files.setAttribute(directory, UNIX_GID, 10001, LinkOption.NOFOLLOW_LINKS);
        }
        Files.getFileAttributeView(directory, java.nio.file.attribute.PosixFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS).setPermissions(PosixFilePermissions.fromString(PRIVATE_DIRECTORY_PERMISSIONS));
    }
}
