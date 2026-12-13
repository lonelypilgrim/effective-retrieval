package io.effective.retrieval.core.api.plugin.sdk;

import io.effective.retrieval.core.api.model.TestScopePredicate;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Feature 466 (FR-003, FR-007): a pruned name-walk from the project root, shared by the plugins whose
 * resolved roots miss files on component and multi-module layouts (FreeMarker, JavaScript). The full
 * contract is {@code specs/466-nested-plugin-roots/contracts/name-walk-contract.md}.
 *
 * <p>Filters, in order: pruned directories ({@link PrunedDirectoryNames#isPruned}, the walk base
 * excepted) and excluded roots are skipped as whole subtrees; a file must be regular (a symlink to a
 * regular file counts, D6), match {@code fileNamePredicate}, and, when {@code ancestorDirectoryNames}
 * is non-empty, have a directory segment below the root in that set. Such a file is <em>admitted</em>
 * and counted in {@link Result#admittedCount()} (FR-008). Admitted files that
 * {@link TestScopePredicate#isTestSourceLocation} classifies as test-scoped, or whose real path leaves
 * the project root (D8, skipped silently: the helper has no sink), are dropped. The survivors are
 * sorted by their {@code /}-separated project-relative path with {@link String#compareTo}, and
 * {@code accept} is called exactly once per survivor, in that order, after every other filter (D5).
 *
 * <p>Root containment is lexical and segment-wise ({@link Path#startsWith(Path)}), not real-path (D7).
 * Directory symlinks are never followed (D6). An unreadable subdirectory loses only its own subtree:
 * visitor failures continue (D22). Documented limits, not special-cased (D23): a project root whose
 * final element is a symlink yields {@link Result#empty()}, because the traversal visits only the link
 * entry; and on a case-insensitive filesystem a resolved root spelled in a different case from disk is
 * not excluded, so a file under it can be extracted twice.
 *
 * @since 466
 */
public final class PluginNameWalk {

    private PluginNameWalk() {
    }

    /**
     * Walks {@code projectRoot} and returns the accepted files plus the admitted count.
     *
     * @param projectRoot the project root; a missing or non-directory root yields {@link Result#empty()}
     * @param fileNamePredicate tested on each file's base name
     * @param ancestorDirectoryNames null or empty for no ancestor restriction; matched exactly against
     *        directory segments strictly below the root
     * @param excludedRoots absolute resolved roots ({@code ResolvedScope.includedPaths()}); null for none
     * @param accept the plugin's file-selection predicate, given the {@code /}-separated relative path
     */
    public static Result walk(
            Path projectRoot,
            Predicate<String> fileNamePredicate,
            Set<String> ancestorDirectoryNames,
            Collection<Path> excludedRoots,
            Predicate<String> accept) {
        Objects.requireNonNull(projectRoot, "projectRoot");
        Objects.requireNonNull(fileNamePredicate, "fileNamePredicate");
        Objects.requireNonNull(accept, "accept");
        Set<String> ancestors = ancestorDirectoryNames == null ? Set.of() : ancestorDirectoryNames;
        List<Path> roots = normalizedRoots(excludedRoots);
        Path base = projectRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(base)) {
            return Result.empty();
        }
        Path realBase;
        try {
            realBase = base.toRealPath();
        } catch (IOException ex) {
            return Result.empty();
        }
        Map<String, Path> candidates = new TreeMap<>();
        int[] admitted = {0};
        try {
            Files.walkFileTree(base, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            if (!dir.equals(base) && PrunedDirectoryNames.isPruned(dir.getFileName().toString())) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            for (Path root : roots) {
                                if (dir.startsWith(root)) {
                                    return FileVisitResult.SKIP_SUBTREE;
                                }
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            boolean regular = attrs.isRegularFile()
                                    || (attrs.isSymbolicLink() && Files.isRegularFile(file));
                            if (!regular || !fileNamePredicate.test(file.getFileName().toString())) {
                                return FileVisitResult.CONTINUE;
                            }
                            Path relative = base.relativize(file);
                            if (!ancestors.isEmpty() && !hasAncestor(relative, ancestors)) {
                                return FileVisitResult.CONTINUE;
                            }
                            admitted[0]++;
                            String relativePath = relative.toString().replace('\\', '/');
                            if (TestScopePredicate.isTestSourceLocation(relativePath)) {
                                return FileVisitResult.CONTINUE;
                            }
                            if (!insideRealBase(file, realBase)) {
                                return FileVisitResult.CONTINUE;
                            }
                            candidates.put(relativePath, base.resolve(relative));
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException ex) {
            return Result.empty();
        }
        List<Path> accepted = new ArrayList<>();
        for (Map.Entry<String, Path> candidate : candidates.entrySet()) {
            if (accept.test(candidate.getKey())) {
                accepted.add(candidate.getValue());
            }
        }
        return new Result(accepted, admitted[0]);
    }

    private static List<Path> normalizedRoots(Collection<Path> excludedRoots) {
        if (excludedRoots == null) {
            return List.of();
        }
        List<Path> roots = new ArrayList<>(excludedRoots.size());
        for (Path root : excludedRoots) {
            if (root == null || !root.isAbsolute()) {
                throw new IllegalArgumentException("excluded root must be an absolute path: " + root);
            }
            roots.add(root.toAbsolutePath().normalize());
        }
        return roots;
    }

    /** True when a directory segment of {@code relative}, excluding the file name, is in {@code names}. */
    private static boolean hasAncestor(Path relative, Set<String> names) {
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            if (names.contains(relative.getName(i).toString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean insideRealBase(Path file, Path realBase) {
        try {
            return file.toRealPath().startsWith(realBase);
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * The walk's outcome: the accepted files (absolute, normalised, in {@code accept} order) and the
     * number of files the name and ancestor filters admitted before test scope, real path and
     * {@code accept} (FR-008).
     */
    public record Result(List<Path> acceptedFiles, int admittedCount) {
        public Result {
            acceptedFiles = List.copyOf(acceptedFiles);
            if (admittedCount < 0) {
                throw new IllegalArgumentException("admittedCount must be >= 0: " + admittedCount);
            }
        }

        public static Result empty() {
            return new Result(List.of(), 0);
        }
    }
}
