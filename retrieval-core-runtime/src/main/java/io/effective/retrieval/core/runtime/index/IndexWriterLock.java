package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class IndexWriterLock {
    // Feature 252 (FR-005): per-class JUL logger for swallowed lock-cleanup diagnostics. JUL defaults to
    // stderr (no ConsoleHandler/stdout sink) so MCP stdio JSON-RPC framing is not corrupted (FR-009).
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(IndexWriterLock.class.getName());
    private static final String LOCK_FILE = "index-writer.lock";
    /** Feature 532: held only by a reindex child for its lifetime; every writer probes it after the main lock. */
    public static final String CHILD_LOCK_FILE = "index-writer.child.lock";
    private static final ConcurrentHashMap<Path, Object> RESERVATIONS = new ConcurrentHashMap<>();

    public Optional<LockHandle> tryAcquire(Path projectRoot) {
        return tryAcquireWorkspace(IndexingCoordinator.workspacePath(projectRoot));
    }

    /** Acquire for indexing without creating a missing project root. */
    public Optional<LockHandle> tryAcquireForIndex(Path projectRoot) {
        return tryAcquireWorkspace(IndexingCoordinator.workspacePath(projectRoot), false);
    }

    /**
     * Feature 532 (plan D4): the reindex child's capability. Granted only while ANOTHER process holds the main
     * lock, and only if no other child holds {@link #CHILD_LOCK_FILE}. The handle covers the root
     * ({@link LockHandle#requireRoot} passes) and releases only the child lock.
     */
    public Optional<LockHandle> acquireDelegated(Path projectRoot) {
        Path workspace = IndexingCoordinator.workspacePath(projectRoot).toAbsolutePath().normalize();
        try {
            if (!Files.isDirectory(workspace)) {
                return Optional.empty();
            }
            Path canonicalRoot = rootOf(workspace).toRealPath();
            Path realWorkspace = workspace.toRealPath();
            Path mainIdentity = realWorkspace.resolve(LOCK_FILE);
            // This process holding the main lock is not delegation; and probing it here would release it (POSIX).
            if (RESERVATIONS.containsKey(mainIdentity) || !heldByAnotherProcess(mainIdentity)) {
                return Optional.empty();
            }
            Path childIdentity = realWorkspace.resolve(CHILD_LOCK_FILE);
            Object reservation = new Object();
            if (RESERVATIONS.putIfAbsent(childIdentity, reservation) != null) {
                return Optional.empty();
            }
            return open(workspace.resolve(CHILD_LOCK_FILE), canonicalRoot, childIdentity, reservation, false);
        } catch (IOException ex) {
            throw new IndexingException("Unable to acquire the delegated index writer lock in " + workspace, ex);
        }
    }

    /**
     * Probes a lock this process does not hold: true when another process holds it. A probe that gets the lock
     * releases it at once, so the probing process never keeps it.
     */
    private static boolean heldByAnotherProcess(Path identity) throws IOException {
        if (!Files.exists(identity, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(identity, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            FileLock probe = channel.tryLock();
            if (probe == null) {
                return true;
            }
            probe.release();
            return false;
        } catch (java.nio.file.NoSuchFileException ex) {
            return false;
        } catch (OverlappingFileLockException ex) {
            return true;
        }
    }

    /**
     * Feature 532 (plan D4): after any writer takes the main lock, a held child lock means a reindex child (perhaps
     * orphaned by a server that already died) may still be writing. Checked under this JVM's reservation first, so a
     * process never opens and closes a descriptor on a child lock it holds itself.
     */
    private static boolean childLockHeld(Path mainIdentity) throws IOException {
        Path childIdentity = mainIdentity.resolveSibling(CHILD_LOCK_FILE);
        return RESERVATIONS.containsKey(childIdentity) || heldByAnotherProcess(childIdentity);
    }

    Optional<LockHandle> tryAcquireWorkspace(Path workspace) {
        return tryAcquireWorkspace(workspace, true);
    }

    private Optional<LockHandle> tryAcquireWorkspace(Path workspace, boolean createParents) {
        Path absoluteWorkspace = workspace.toAbsolutePath().normalize();
        Path lockPath = absoluteWorkspace.resolve(LOCK_FILE);
        try {
            if (createParents) {
                Files.createDirectories(absoluteWorkspace);
            } else if (!Files.isDirectory(absoluteWorkspace)) {
                createWorkspace(absoluteWorkspace);
            }
            Path canonicalRoot = rootOf(absoluteWorkspace).toRealPath();
            Path identity = absoluteWorkspace.toRealPath().resolve(LOCK_FILE);
            Object reservation = new Object();
            // On POSIX, closing a second descriptor can release the first process lock.
            if (RESERVATIONS.putIfAbsent(identity, reservation) != null) {
                return Optional.empty();
            }
            return open(lockPath, canonicalRoot, identity, reservation, true);
        } catch (IOException ex) {
            Path root = rootOf(absoluteWorkspace);
            if (!createParents && !Files.isDirectory(root)) {
                throw ChangeDetector.inputFailure(root, "enumerate", root, ex);
            }
            throw new IndexingException("Unable to acquire index writer lock " + lockPath, ex);
        }
    }

    private static void createWorkspace(Path workspace) throws IOException {
        try {
            Files.createDirectory(workspace);
        } catch (FileAlreadyExistsException ex) {
            if (!Files.isDirectory(workspace)) {
                throw ex;
            }
        }
    }

    private static Path rootOf(Path workspace) {
        return workspace.resolve("..").normalize();
    }

    private static Optional<LockHandle> open(Path lockPath, Path canonicalRoot, Path identity, Object reservation,
            boolean probeChildLock) throws IOException {
        FileChannel channel = null;
        boolean transferred = false;
        try {
            channel = FileChannel.open(identity, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                return Optional.empty();
            }
            if (probeChildLock && childLockHeld(identity)) {
                lock.release();
                return Optional.empty();
            }
            LockHandle owner = new LockHandle(lockPath, canonicalRoot, identity, reservation, channel, lock);
            transferred = true;
            return Optional.of(owner);
        } catch (OverlappingFileLockException ex) {
            return Optional.empty();
        } finally {
            if (!transferred) {
                try {
                    if (channel != null) {
                        channel.close();
                    }
                } catch (IOException ex) {
                    LOG.log(java.util.logging.Level.WARNING, "index writer lock acquisition cleanup failed", ex);
                } finally {
                    RESERVATIONS.remove(identity, reservation);
                }
            }
        }
    }

    public static final class LockHandle implements AutoCloseable {
        private final Path lockPath;
        private final Path canonicalRoot;
        private final Path identity;
        private final Object reservation;
        private final FileChannel channel;
        private final FileLock lock;
        private volatile boolean closed;

        private LockHandle(Path lockPath, Path canonicalRoot, Path identity, Object reservation,
                           FileChannel channel, FileLock lock) {
            this.lockPath = lockPath;
            this.canonicalRoot = canonicalRoot;
            this.identity = identity;
            this.reservation = reservation;
            this.channel = channel;
            this.lock = lock;
        }

        public Path projectRoot() {
            return rootOf(lockPath.getParent());
        }

        public Path lockPath() {
            return lockPath;
        }

        // package-private for unit testing (testability seam); not part of the public API
        FileChannel channel() {
            return channel;
        }

        /** Check that the caller's live writer capability covers this root and its current workspace. */
        public void requireRoot(Path projectRoot) {
            requireWorkspace(IndexingCoordinator.workspacePath(projectRoot));
        }

        void requireWorkspace(Path workspace) {
            Path requested = workspace.toAbsolutePath().normalize();
            try {
                if (!closed && lock.isValid() && canonicalRoot.equals(rootOf(requested).toRealPath())
                        && identity.getParent().equals(requested.toRealPath())) {
                    return;
                }
            } catch (IOException ex) {
                throw new IllegalArgumentException("Unable to verify index writer ownership.", ex);
            }
            throw new IllegalArgumentException("Index writer capability does not own this workspace.");
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                lock.release();
            } catch (IOException ex) {
                // Best effort; closing the channel below also releases the lock.
                // Feature 252 (site 4, FR-001a/FR-004): log the swallowed release failure at WARNING.
                LOG.log(java.util.logging.Level.WARNING,
                        "index writer lock release failed for " + lockPath, ex);
            } finally {
                try {
                    channel.close();
                } catch (IOException ex) {
                    // Feature 252 (site 5, FR-001a/FR-004): log the swallowed channel-close failure at WARNING.
                    LOG.log(java.util.logging.Level.WARNING,
                            "index writer lock channel close failed for " + lockPath, ex);
                } finally {
                    RESERVATIONS.remove(identity, reservation);
                }
            }
        }
    }
}
