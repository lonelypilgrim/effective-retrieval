package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 349 (FR-002, FR-026, FR-026a) — ONE directory walk of the indexed project root, yielding
 * THREE products: conventional source-directory candidates, located {@code settings.gradle(.kts)}
 * paths, and directories carrying a build file.
 *
 * <p><b>One walk, not three.</b> The three products share their pruning rules exactly (FR-007c), so
 * separating them would duplicate the rules and invite them to drift — and would multiply the
 * always-on walk cost that FR-025 has to report honestly. {@code SettingsFileLocator} and the
 * empty-module record CONSUME this scan's products; neither opens a walk of its own.
 *
 * <p><b>{@code walkFileTree}, not {@code Files.walk}.</b> Only a {@link FileVisitor} can decline to
 * descend. {@code Files.walk} is a lazy stream whose {@code filter} still visits every descendant,
 * so no formulation of it can implement FR-026a.
 *
 * <p><b>Measured figures live in {@code specs/349-always-scan-source-roots/measurements/walk-cost.md}
 * and are deliberately not repeated here.</b> An earlier version of this javadoc carried two
 * estimates that the measurement later withdrew as false — a number kept in two places rots in one
 * of them, and the one that rots is the copy nobody re-runs.
 *
 * @since 349
 */
class ProjectDirectoryScan {

    /**
     * Upper bound on representative .java files retained for source-root recovery. Recovery only
     * ever runs when NO detector resolved a java root, and a root is derived from a package
     * declaration, so a few thousand samples already cover far more distinct roots than any real
     * project has. The cap bounds memory on a pathological tree rather than tuning quality.
     */
    private static final int JAVA_SAMPLE_CAP = 20_000;

    private static final List<String> SETTINGS_FILE_NAMES =
            List.of("settings.gradle", "settings.gradle.kts");
    private static final List<String> BUILD_FILE_NAMES =
            List.of("pom.xml", "build.gradle", "build.gradle.kts");

    private int invocations;

    /** One conventional directory the scan accepted, with the kind the predicate assigned it. */
    record Candidate(ProjectProfileRootKind kind, String path) {
    }

    /**
     * The three products of one traversal, plus the partial-walk flag.
     *
     * <p>{@code visitedDirectories} exists so a test can assert that a pruned subtree was NOT
     * descended into. "We only walk the directories we need" is otherwise a claim nothing checks.
     */
    record Result(
            List<Candidate> candidates,
            List<String> settingsPaths,
            List<String> buildFileDirectories,
            List<String> visitedDirectories,
            List<String> enteredDirectories,
            List<String> javaFileSamples,
            boolean partialWalk
    ) {
        Result {
            candidates = List.copyOf(candidates);
            javaFileSamples = List.copyOf(javaFileSamples == null ? List.of() : javaFileSamples);
            settingsPaths = List.copyOf(settingsPaths);
            buildFileDirectories = List.copyOf(buildFileDirectories);
            visitedDirectories = List.copyOf(visitedDirectories);
            enteredDirectories = List.copyOf(enteredDirectories);
        }

        List<String> candidatePaths() {
            return candidates.stream().map(Candidate::path).toList();
        }
    }

    /** How many times {@link #scan(Path)} has run. The observable seam for the once-per-resolve pin. */
    int invocations() {
        return invocations;
    }

    Result scan(Path projectRoot) {
        invocations++;
        Path root = projectRoot.toAbsolutePath().normalize();
        Map<String, ProjectProfileRootKind> candidates = new LinkedHashMap<>();
        List<String> settings = new ArrayList<>();
        List<String> buildFileDirectories = new ArrayList<>();
        List<String> visited = new ArrayList<>();
        // Every directory the visitor was ENTERED for, recorded before any refusal check. Without
        // this, pruning a refused subtree has NO observable: each descendant of `build/` is itself
        // refused, so a walk that fails to prune still records nothing and the guard is vacuous.
        // Found by sabotage — replacing SKIP_SUBTREE with CONTINUE left all eight tests green.
        List<String> entered = new ArrayList<>();
        // Feature: non-conventional source-root recovery. ONE representative .java file per
        // directory, collected in this SAME walk -- no second traversal, so the invocation-count
        // guard still holds. Only directories the walk actually ENTERED can contribute, so a
        // refused or symlink-escaping subtree can never re-enter through this door.
        Map<String, String> javaSamples = new LinkedHashMap<>();
        boolean[] partial = {false};

        try {
            Files.walkFileTree(root, new FileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    String relative = relative(root, dir);
                    entered.add(relative);
                    if (!relative.isEmpty() && ConventionalSourceLayout.refusalReason(relative).isPresent()) {
                        // FR-026: a refused subtree is not traversed. Build output is never indexed,
                        // and on a clean checkout this prunes almost nothing — it is a correctness
                        // rule, not the performance lever.
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    visited.add(relative);
                    recordFiles(root, dir, settings, buildFileDirectories);
                    Optional<ProjectProfileRootKind> kind = ConventionalSourceLayout.kindOf(relative);
                    if (kind.isPresent()) {
                        candidates.put(relative, kind.get());
                        // FR-026a: everything below a conventional directory is refused by FR-014
                        // anyway, whichever origin ultimately owns it — precedence changes the
                        // surviving root's provenance, never whether its descendants are eligible.
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    Path parent = file.getParent();
                    if (parent != null && attrs.isRegularFile()
                            && file.getFileName().toString().endsWith(".java")
                            && javaSamples.size() < JAVA_SAMPLE_CAP) {
                        javaSamples.putIfAbsent(relative(root, parent), relative(root, file));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    // A partial walk must SAY so. A truncated inventory is otherwise
                    // indistinguishable from a small project, and every count derived from it
                    // silently understates (feature 345's lesson, in the other API).
                    partial[0] = true;
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    if (exc != null) {
                        partial[0] = true;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            partial[0] = true;
        }

        List<Candidate> ordered = candidates.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new Candidate(entry.getValue(), entry.getKey()))
                .toList();
        settings.sort(Comparator.naturalOrder());
        buildFileDirectories.sort(Comparator.naturalOrder());
        visited.sort(Comparator.naturalOrder());
        entered.sort(Comparator.naturalOrder());
        List<String> samples = new ArrayList<>(javaSamples.values());
        samples.sort(Comparator.naturalOrder());
        return new Result(ordered, settings, buildFileDirectories, visited, entered, samples, partial[0]);
    }

    private static void recordFiles(Path root, Path dir, List<String> settings,
            List<String> buildFileDirectories) {
        for (String name : SETTINGS_FILE_NAMES) {
            if (Files.isRegularFile(dir.resolve(name))) {
                settings.add(relative(root, dir.resolve(name)));
            }
        }
        for (String name : BUILD_FILE_NAMES) {
            if (Files.isRegularFile(dir.resolve(name))) {
                buildFileDirectories.add(relative(root, dir));
                return;
            }
        }
    }

    private static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }
}
