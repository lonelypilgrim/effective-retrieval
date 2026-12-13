package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Feature 157 (FR-002, D2): classifies the current working tree into added / modified / deleted /
 * unchanged relative to the fact-cache key-set, from ONE project {@link FileSelector} walk and a
 * per-file content-hash compare. NEVER trusts a caller-supplied file list (FR-002). A rename is
 * detected as delete + add (content-hash keying treats a move as a new path + a missing old path).
 *
 * <p>The changed-file {@link FileSelector} (accepts exactly {@code added ∪ modified}) is composed
 * via the existing {@code FileSelector.refinedBy} seam so each extractor's {@code accepts()} gate
 * reads ONLY changed files; unchanged files reload their cached facts (D3).
 */
public final class ChangeDetector {

    interface InputAccess {
        default Stream<Path> walk(Path root) throws IOException {
            return Files.walk(root);
        }

        default void visit(Path root, Predicate<Path> ignorableFailure, java.util.function.Consumer<Path> file)
                throws IOException {
            try (var paths = walk(root)) {
                paths.forEach(file);
            }
        }

        default String hash(Path file) throws IOException {
            return FileFactCache.contentHash(Files.readAllBytes(file));
        }
    }

    static final InputAccess FILES = new InputAccess() {
        @Override
        public void visit(Path root, Predicate<Path> ignorableFailure, java.util.function.Consumer<Path> file)
                throws IOException {
            Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) {
                    // Readable excluded trees still contribute to the project-wide coverage census.
                    return ownWorkspace(relativize(root, path)) ? java.nio.file.FileVisitResult.SKIP_SUBTREE
                            : java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFile(Path path, BasicFileAttributes attributes) {
                    file.accept(path);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult visitFileFailed(Path path, IOException failure) throws IOException {
                    if (!ignorableFailure.test(path)) {
                        throw failure;
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
                    return failure == null ? java.nio.file.FileVisitResult.CONTINUE : visitFileFailed(path, failure);
                }
            });
        }
    };

    static boolean ownWorkspace(String relative) {
        return ".effective-retrieval".equals(relative) || CoverageCensusProjector.isOwnWorkspacePath(relative);
    }

    static boolean excludedFromWalk(Path root, FileSelector selector, Path path) {
        String relative = relativize(root, path);
        return ownWorkspace(relative) || !relative.isEmpty() && selector.excludesSubtree(relative);
    }

    private ChangeDetector() {
    }

    /** The change classification for one re-index run (data-model.md §ChangeSet). */
    public record ChangeSet(
            Set<String> added,
            Set<String> modified,
            Set<String> deleted,
            Set<String> unchanged,
            Map<String, String> observedHashes
    ) {
        public ChangeSet(Set<String> added, Set<String> modified, Set<String> deleted, Set<String> unchanged) {
            this(added, modified, deleted, unchanged, Map.of());
        }

        public ChangeSet {
            added = sortedCopy(added);
            modified = sortedCopy(modified);
            deleted = sortedCopy(deleted);
            unchanged = sortedCopy(unchanged);
            observedHashes = Map.copyOf(observedHashes);
        }

        private static Set<String> sortedCopy(Set<String> values) {
            return values == null ? Set.of()
                    : java.util.Collections.unmodifiableSet(new TreeSet<>(values));
        }

        /** True iff exactly one file changed and it was a MODIFY (no add/delete) — the v1 fast path. */
        public boolean isSingleFileModify() {
            return added.isEmpty() && deleted.isEmpty() && modified.size() == 1;
        }

        /** True iff nothing changed at all (the FR-020 no-op candidate). */
        public boolean isNoOp() {
            return added.isEmpty() && modified.isEmpty() && deleted.isEmpty();
        }

        /** The files whose facts must be re-extracted: {@code added ∪ modified}. */
        public Set<String> changedFiles() {
            Set<String> changed = new TreeSet<>(added);
            changed.addAll(modified);
            return java.util.Collections.unmodifiableSet(changed);
        }
    }

    /**
     * Walks {@code projectRoot} applying the project {@code fileSelector} + {@code secretSkip}
     * (the superset of files any plugin could read), hashing each accepted file, and compares
     * against {@code cachedEntries} (relpath → entry, carrying the prior {@code contentHash}).
     */
    public static ChangeSet detect(Path projectRoot, FileSelector fileSelector,
            Predicate<String> secretSkip, Map<String, FileFactCache.FileFactEntry> cachedEntries) {
        return detect(projectRoot, fileSelector, secretSkip, cachedEntries, FILES);
    }

    static ChangeSet detect(Path projectRoot, FileSelector fileSelector,
            Predicate<String> secretSkip, Map<String, FileFactCache.FileFactEntry> cachedEntries,
            InputAccess input) {
        Map<String, String> currentHashes = new LinkedHashMap<>();
        try {
            input.visit(projectRoot, path -> excludedFromWalk(projectRoot, fileSelector, path), file -> {
                String rel = relativize(projectRoot, file);
                if (rel.isEmpty() || ownWorkspace(rel) || secretSkip.test(rel) || !fileSelector.accepts(rel)
                        || !regularFile(projectRoot, file)) {
                    return;
                }
                currentHashes.put(rel, readHash(projectRoot, file, input));
            });
        } catch (IOException | java.io.UncheckedIOException ex) {
            throw inputFailure(projectRoot, "enumerate", null, ex);
        }

        Set<String> added = new TreeSet<>();
        Set<String> modified = new TreeSet<>();
        Set<String> unchanged = new TreeSet<>();
        for (Map.Entry<String, String> entry : currentHashes.entrySet()) {
            String rel = entry.getKey();
            FileFactCache.FileFactEntry cached = cachedEntries.get(rel);
            if (cached == null) {
                added.add(rel);
            } else if (java.util.Objects.equals(cached.contentHash(), entry.getValue())) {
                unchanged.add(rel);
            } else {
                modified.add(rel);
            }
        }
        Set<String> deleted = new TreeSet<>();
        for (String cachedRel : cachedEntries.keySet()) {
            if (!currentHashes.containsKey(cachedRel)) {
                deleted.add(cachedRel);
            }
        }
        return new ChangeSet(added, modified, deleted, unchanged, currentHashes);
    }

    /**
     * Builds the changed-file selector that accepts exactly {@code changedFiles}. An empty set
     * yields a selector that accepts NOTHING (so a no-op run extracts no files). Implemented as a
     * direct membership test (not a glob list) so a path with glob metacharacters cannot be
     * mis-matched.
     */
    public static FileSelector changedFileSelector(Set<String> changedFiles) {
        return FileSelector.matchingExactly(changedFiles);
    }

    static boolean regularFile(Path root, Path path) {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class).isRegularFile();
        } catch (NoSuchFileException ex) {
            if (Files.isSymbolicLink(path)) {
                return false;
            }
            throw inputFailure(root, "stat", path, ex);
        } catch (IOException ex) {
            throw inputFailure(root, "stat", path, ex);
        }
    }

    static String readHash(Path root, Path file, InputAccess input) {
        try {
            return input.hash(file);
        } catch (IOException ex) {
            throw inputFailure(root, "read", file, ex);
        }
    }

    static IndexAttemptFailure inputFailure(Path root, String operation, Path file, Exception cause) {
        Throwable io = cause instanceof java.io.UncheckedIOException unchecked ? unchecked.getCause() : cause;
        if (file == null && io instanceof FileSystemException fs && fs.getFile() != null) {
            file = Path.of(fs.getFile());
        }
        Path absoluteRoot = root.toAbsolutePath().normalize();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("operation", operation);
        if (file != null && file.toAbsolutePath().normalize().startsWith(absoluteRoot)) {
            String relative = relativize(absoluteRoot, file.toAbsolutePath().normalize());
            details.put("path", relative.isEmpty() ? "." : relative);
        }
        return new IndexAttemptFailure(new Diagnostic("index.input_unreadable", DiagnosticSeverity.ERROR,
                "Cannot verify selected indexing inputs.", List.of(), null, List.of(),
                "Restore access or exclude the path if it should not be indexed, then reindex.", "not-indexed", "indexing-coordinator", details), cause);
    }

    private static String relativize(Path root, Path file) {
        try {
            return root.relativize(file).toString().replace(java.io.File.separatorChar, '/');
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }
}
