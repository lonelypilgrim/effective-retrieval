package io.effective.retrieval.core.runtime.quality;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver.ResolvedRoot;
import io.effective.retrieval.core.runtime.index.MavenProjectRootDetector;
import io.effective.retrieval.core.runtime.index.ProjectProfileResolver;
import io.effective.retrieval.core.runtime.profile.ProjectProfileLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

public class FeatureLocCounter {
    private static final Set<String> GENERATED_SEGMENTS = Set.of("target", "build", "generated", "docs");
    // Feature 265: the detected-source-root kinds that classify a file as TEST in Tier 1.
    private static final Set<String> TEST_ROOT_KINDS = Set.of(
            ProjectProfileRootKinds.JAVA_TEST.name(), ProjectProfileRootKinds.RESOURCE_TEST.name());

    public LocReport count(Path root) {
        if (root == null || !Files.exists(root)) {
            return new LocReport(List.of());
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        return count(normalizedRoot, resolveRoots(normalizedRoot));
    }

    /**
     * Feature 265 test seam: classify against an EXPLICIT {@link ResolvedRoot} set rather than
     * re-resolving from disk. Package-visible so unit tests can drive deterministic root-set and
     * tie-break cases that no real filesystem layout can produce. Production {@link #count(Path)}
     * supplies the resolver-derived roots.
     */
    LocReport count(Path normalizedRoot, List<ResolvedRoot> roots) {
        TreeMap<String, MutableLocCount> modules = new TreeMap<>();
        try (Stream<Path> stream = Files.walk(normalizedRoot)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> isTracked(normalizedRoot, path))
                    .forEach(path -> addFile(normalizedRoot, modules, path, roots));
            return new LocReport(modules.entrySet().stream()
                    .map(entry -> new ModuleLocCount(entry.getKey(),
                            entry.getValue().productionJavaLoc,
                            entry.getValue().executableTestLoc))
                    .toList());
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to count feature LOC under " + normalizedRoot, ex);
        }
    }

    /**
     * Feature 265 (FR-003/FR-003b): resolve the detected source roots for {@code root} using the SAME
     * machinery indexing uses — load {@code retrieval-profile.yml} via {@link ProjectProfileLoader},
     * assemble the configured {@link ProjectProfile}, and resolve via the full detector union (Maven +
     * Gradle + component) of {@link ProjectProfileResolver}. Mirrors {@code IndexingCoordinator#doIndex},
     * so profile-declared {@code java.test}/production overrides are honored identically on CLI and MCP.
     * Never throws (profile load is best-effort and diagnostics are discarded for the LOC measurement).
     */
    private static List<ResolvedRoot> resolveRoots(Path normalizedRoot) {
        try {
            List<Diagnostic> sink = new ArrayList<>();
            ProjectProfileLoader.LoadedProfile loaded =
                    new ProjectProfileLoader().loadProfile(normalizedRoot, sink);
            ProjectProfile configuredProfile = new ProjectProfile("default", normalizedRoot,
                    loaded.includePatterns(), loaded.excludePatterns(), loaded.pluginSettings(),
                    loaded.manualLinks(), loaded.sourceRoots(), "default");
            return new ProjectProfileResolver(new MavenProjectRootDetector())
                    .resolve(normalizedRoot, configuredProfile)
                    .roots();
        } catch (RuntimeException ex) {
            // Best-effort: a resolver failure must not break the LOC measurement. Fall back to the
            // Tier-2 segment fallback alone (empty root set), which is fully deterministic.
            return List.of();
        }
    }

    private void addFile(Path root, TreeMap<String, MutableLocCount> modules, Path path,
            List<ResolvedRoot> roots) {
        String module = moduleName(root, path);
        MutableLocCount count = modules.computeIfAbsent(module, ignored -> new MutableLocCount());
        int loc = executableLoc(path);
        String rel = root.relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/');
        if (classifyTest(rel, roots)) {
            count.executableTestLoc += loc;
        } else {
            count.productionJavaLoc += loc;
        }
    }

    private String moduleName(Path root, Path path) {
        Path relative = root.relativize(path.toAbsolutePath().normalize());
        if (relative.getNameCount() <= 1) {
            return ".";
        }
        Path current = root;
        String module = relative.getName(0).toString();
        for (int i = 0; i < relative.getNameCount() - 1; i++) {
            current = current.resolve(relative.getName(i));
            if (Files.exists(current.resolve("pom.xml"))) {
                module = root.relativize(current).toString().replace('\\', '/');
            }
        }
        return module;
    }

    private boolean isTracked(Path root, Path path) {
        Path relative = root.relativize(path.toAbsolutePath().normalize());
        for (Path segment : relative) {
            String name = segment.toString();
            if (name.startsWith(".")) {
                return false;
            }
            if (GENERATED_SEGMENTS.contains(name)) {
                return false;
            }
        }
        String normalized = path.toString().replace('\\', '/');
        return !normalized.endsWith("package-info.java");
    }

    /**
     * Feature 265: the two-tier source-root-aware test/production classifier (replaces the old
     * anywhere-in-path substring rule). {@code rel} is the project-root-relative, forward-slashed path.
     *
     * <p><b>Tier 1</b> — match {@code rel} against the detected {@code roots}: a file under a
     * {@code java.test}/{@code resource.test} root is TEST; under any other detected root is PRODUCTION.
     * Containment is segment-wise (never a naive prefix). When several roots match, the most-specific
     * (longest, by segment count) wins; on a segment-length tie a test root wins over a production root
     * (FR-003a). The Tier-1-first ordering is load-bearing: a {@code test}-named PRODUCTION module lives
     * under a production root and is classified PRODUCTION here, so it NEVER reaches Tier 2.
     *
     * <p><b>Tier 2</b> (only when no detected root matches) — a deterministic whole-path-SEGMENT
     * fallback: TEST iff {@code rel} contains the consecutive segments {@code src/test} OR a whole
     * {@code test}/{@code tests} directory segment; else PRODUCTION. Whole-segment only, so
     * {@code src/test-backup/}, {@code testing/}, {@code tester/}, {@code integrationTest/} are NOT test,
     * while a real {@code tests/} source tree (e.g. ER's {@code <testSourceDirectory>../tests}) is.
     *
     * <p>Package-visible test seam (FR-003a tie-break, most-specific-root cases).
     */
    static boolean classifyTest(String rel, List<ResolvedRoot> roots) {
        // Tier 1: detected source roots.
        int bestLength = -1;
        boolean bestIsTest = false;
        boolean bestTie = false;
        if (roots != null) {
            for (ResolvedRoot root : roots) {
                if (!root.included() || !isUnderSegmentwise(rel, root.path())) {
                    continue;
                }
                int length = segmentLength(root.path());
                boolean isTest = TEST_ROOT_KINDS.contains(root.kind().name());
                if (length > bestLength) {
                    bestLength = length;
                    bestIsTest = isTest;
                    bestTie = false;
                } else if (length == bestLength) {
                    // Same specificity: a test root wins the tie (documented FR-003a tie-break).
                    if (isTest != bestIsTest) {
                        bestTie = true;
                    }
                }
            }
        }
        if (bestLength >= 0) {
            return bestTie || bestIsTest;
        }

        // Tier 2: deterministic whole-segment fallback.
        return hasTestSegment(rel);
    }

    /** True iff {@code rel} equals {@code rootPath} or descends from it on a path-SEGMENT boundary. */
    private static boolean isUnderSegmentwise(String rel, String rootPath) {
        if (rootPath.isEmpty()) {
            return false;
        }
        return rel.equals(rootPath) || rel.startsWith(rootPath + "/");
    }

    private static int segmentLength(String path) {
        if (path.isEmpty()) {
            return 0;
        }
        int count = 1;
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) == '/') {
                count++;
            }
        }
        return count;
    }

    /** Whole-segment test detection: consecutive {@code src/test} OR a whole {@code test}/{@code tests}. */
    private static boolean hasTestSegment(String rel) {
        String[] segments = rel.split("/");
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            if ("test".equals(segment) || "tests".equals(segment)) {
                return true;
            }
            if ("src".equals(segment) && i + 1 < segments.length && "test".equals(segments[i + 1])) {
                return true;
            }
        }
        return false;
    }

    private int executableLoc(Path path) {
        try (Stream<String> lines = Files.lines(path)) {
            return (int) lines.map(String::trim)
                    .filter(line -> !line.isEmpty())
                    .filter(line -> !line.startsWith("//"))
                    .filter(line -> !line.startsWith("/*"))
                    .filter(line -> !line.startsWith("*"))
                    .filter(line -> !line.startsWith("@"))
                    .filter(line -> !line.startsWith("package "))
                    .filter(line -> !line.startsWith("import "))
                    .filter(line -> !line.equals("{"))
                    .filter(line -> !line.equals("}"))
                    .count();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to count LOC for " + path, ex);
        }
    }

    public record LocReport(List<ModuleLocCount> modules) {
        public LocReport {
            modules = List.copyOf(modules == null ? List.of() : modules);
        }

        public int productionJavaLoc() {
            return modules.stream().mapToInt(ModuleLocCount::productionJavaLoc).sum();
        }

        public int executableTestLoc() {
            return modules.stream().mapToInt(ModuleLocCount::executableTestLoc).sum();
        }

        public double ratio() {
            return FeatureLocCounter.ratio(executableTestLoc(), productionJavaLoc());
        }

        public boolean passes(double minimumRatio) {
            return ratio() >= minimumRatio;
        }

        public int requiredTestLoc(double minimumRatio) {
            return FeatureLocCounter.requiredTestLoc(productionJavaLoc(), minimumRatio);
        }

        public int testLocGap(double minimumRatio) {
            return FeatureLocCounter.testLocGap(productionJavaLoc(), executableTestLoc(), minimumRatio);
        }
    }

    public record ModuleLocCount(String module, int productionJavaLoc, int executableTestLoc) {
        public double ratio() {
            return FeatureLocCounter.ratio(executableTestLoc, productionJavaLoc);
        }

        public boolean meetsMinimum(double minimumRatio) {
            return ratio() >= minimumRatio;
        }

        public int testLocGap(double minimumRatio) {
            return FeatureLocCounter.testLocGap(productionJavaLoc, executableTestLoc, minimumRatio);
        }
    }

    private static int requiredTestLoc(int productionJavaLoc, double minimumRatio) {
        if (productionJavaLoc == 0) {
            return 0;
        }
        return (int) Math.ceil(productionJavaLoc * minimumRatio);
    }

    private static int testLocGap(int productionJavaLoc, int executableTestLoc, double minimumRatio) {
        return Math.max(0, requiredTestLoc(productionJavaLoc, minimumRatio) - executableTestLoc);
    }

    private static double ratio(int executableTestLoc, int productionJavaLoc) {
        return productionJavaLoc == 0 ? Double.POSITIVE_INFINITY : (double) executableTestLoc / productionJavaLoc;
    }

    private static final class MutableLocCount {
        private int productionJavaLoc;
        private int executableTestLoc;
    }
}
