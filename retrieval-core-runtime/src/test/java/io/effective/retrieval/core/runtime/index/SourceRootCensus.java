package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 349 (FR-001) — the corpus census. Test scope: it measures production, it is not production.
 *
 * <p><b>One predicate, two traversals.</b> Every accept/refuse decision comes from
 * {@link ConventionalSourceLayout} (FR-001a). The single deliberate divergence is that this census
 * walks <b>unpruned</b> so it can size the population production prunes away (FR-026b path 3) — and
 * it publishes that count rather than leaving the divergence implicit.
 *
 * <p><b>The predicted-origin column never calls {@code resolve()}</b> (FR-001c-2). It answers the
 * <i>naming</i> question — which detector reaches a directory by name — so that rule (50) and
 * SC-004(c) compare two independently derived answers. Deriving it from the resolver would produce a
 * guard that cannot fail.
 */
final class SourceRootCensus {

    static final String MAVEN = "maven-inferred";
    static final String GRADLE = "gradle-inferred";
    static final String COMPONENT = "component-inferred";
    static final String COMPLEMENT = "filesystem-complement";

    /** FR-011's total order, applied to the naming answer. Lower index wins. */
    private static final List<String> ORIGIN_ORDER = List.of(MAVEN, GRADLE, COMPONENT, COMPLEMENT);

    private static final List<String> COMPONENT_CONTAINERS =
            List.of("framework", "applications", "themes", "plugins");
    private static final List<String> SETTINGS_FILES =
            List.of("settings.gradle", "settings.gradle.kts");
    private static final Pattern QUOTED = Pattern.compile("['\"]([^'\"]+)['\"]");
    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    private SourceRootCensus() {
    }

    /** One conventional directory the census saw, with the predicate's verdict on it. */
    record Candidate(String path, String kind, String refusalReason) {
    }

    /** One recoverable directory, with the origin the post-change resolver is predicted to assign. */
    record DeltaRow(String path, String kind, String predictedOrigin) {
    }

    /**
     * One resolved root whose ACTUAL origin differs from the origin the naming question predicted.
     *
     * <p>SC-004(c) and SC-011(b) both say an addition whose origin the census did not predict is not
     * allowed. {@link SourceRootCensusAgreesWithResolverTest} enforces that on fixtures, where it can
     * fail the build; this row carries the same comparison across the corpora those criteria name, so
     * the published claim is a measurement rather than an extrapolation from four fixtures.
     */
    record Misprediction(String path, String predictedOrigin, String actualOrigin) {
    }

    /** One corpus. Every field is regenerable from the corpus root at a given commit. */
    record CorpusCensus(
            String name,
            Map<String, Integer> resolvedTodayByOriginAndKind,
            Map<String, Integer> onDiskByKind,
            List<DeltaRow> recoverableDelta,
            List<Candidate> refused,
            int prunedInProduction,
            boolean hasProfile,
            List<Misprediction> mispredictions
    ) {
    }

    // ---- the unpruned walk ------------------------------------------------------------------

    /**
     * Every conventional directory under {@code root}, accepted or refused, in path order. Walks
     * unpruned; a candidate nested under an accepted one carries {@code nested_under_source_root}
     * rather than being absent, which is what lets the census size what production prunes.
     */
    static List<Candidate> scanUnpruned(Path root) {
        List<String> conventional = new ArrayList<>();
        Map<String, String> refusals = new LinkedHashMap<>();
        Map<String, String> kinds = new LinkedHashMap<>();
        collect(root, root, conventional, refusals, kinds);
        conventional.sort(Comparator.naturalOrder());

        // FR-014 is a property of the candidate SET. Sorting makes an ancestor precede its
        // descendants, so one forward pass suffices — but the rule itself is order-free, which is
        // asserted by feeding both orders in ProjectRootInventoryTest rather than trusting this sort.
        List<String> accepted = new ArrayList<>();
        List<Candidate> out = new ArrayList<>();
        for (String path : conventional) {
            String reason = refusals.get(path);
            if (reason == null && accepted.stream().anyMatch(a -> ConventionalSourceLayout.isNestedUnder(path, a))) {
                reason = ConventionalSourceLayout.NESTED_UNDER_SOURCE_ROOT;
            }
            if (reason == null) {
                accepted.add(path);
            }
            out.add(new Candidate(path, kinds.get(path), reason));
        }
        return List.copyOf(out);
    }

    /** How many candidates the census saw that production's pruned walk never enumerates. */
    static int prunedInProduction(Path root) {
        return prunedInProduction(scanUnpruned(root));
    }

    static int prunedInProduction(List<Candidate> all) {
        List<String> accepted = all.stream().filter(c -> c.refusalReason() == null)
                .map(Candidate::path).toList();
        return (int) all.stream()
                .filter(candidate -> accepted.stream()
                        .anyMatch(a -> ConventionalSourceLayout.isNestedUnder(candidate.path(), a)))
                .count();
    }

    private static void collect(Path root, Path dir, List<String> conventional,
            Map<String, String> refusals, Map<String, String> kinds) {
        List<Path> children;
        try (var stream = Files.list(dir)) {
            // NOFOLLOW_LINKS matches production: ProjectDirectoryScan uses walkFileTree WITHOUT
            // FOLLOW_LINKS, so a directory symlink is never entered. Following them here would give
            // the census a DIFFERENT candidate set from the resolver — FR-001a permits an unpruned
            // walk, not a different set — and an in-tree alias to a conventional tree would be a
            // census hit and a production miss.
            children = stream.filter(child -> Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))
                    .sorted().toList();
        } catch (IOException ex) {
            return;
        }
        for (Path child : children) {
            String relative = relative(root, child);
            String name = child.getFileName().toString();
            // The census walk is UNPRUNED with respect to the FR-014 nesting rule — that is the
            // point. It still skips VCS and package-manager metadata, which contain no source tree
            // and dominate the walk cost: `.git` alone is most of a large checkout's inode count.
            // This is a traversal-cost decision, never a decision about a candidate.
            if (".git".equals(name) || "node_modules".equals(name)) {
                continue;
            }
            Optional<ProjectProfileRootKind> kind = ConventionalSourceLayout.kindOf(relative);
            if (kind.isPresent()) {
                conventional.add(relative);
                kinds.put(relative, kind.get().name());
                ConventionalSourceLayout.refusalReason(relative)
                        .ifPresent(reason -> refusals.put(relative, reason));
            }
            collect(root, child, conventional, refusals, kinds);
        }
    }

    // ---- the naming question (FR-001c-2: no resolve() below this line) -----------------------

    /**
     * The three naming answers for one corpus, computed ONCE. Recomputing them per candidate makes
     * the census quadratic: on {@code liferay-portal} that is ~4,000 delta rows times a full
     * settings-file walk of an 85,450-directory tree, which does not finish in any useful time.
     */
    record NamingIndex(Set<String> maven, Set<String> gradle, Set<String> component) {
        static NamingIndex of(Path root) {
            return new NamingIndex(mavenNamedDirectories(root), gradleNamedDirectories(root),
                    componentNamedDirectories(root));
        }
    }

    /** Convenience for tests and one-off queries; builds the index per call. */
    /**
     * True when production will PUBLISH a root for this candidate — the naming answer plus
     * {@link ConventionalSourceLayout#publishesComplementRoot}. A complement resource candidate on a
     * project with no named resource roots is accepted by the scan and never published, and the
     * census must model that or its delta scores a resolver that does not exist.
     */
    static boolean published(NamingIndex naming, Set<String> namedKinds, String relativePath,
            ProjectProfileRootKind kind) {
        if (!COMPLEMENT.equals(predictedOrigin(naming, relativePath))) {
            return true;
        }
        return ConventionalSourceLayout.publishesComplementRoot(kind, namedKinds);
    }

    /** The kinds the NAMED detectors publish for this project, derived from naming alone. */
    static Set<String> namedKinds(NamingIndex naming, List<Candidate> candidates) {
        Set<String> kinds = new LinkedHashSet<>();
        for (Candidate candidate : candidates) {
            if (candidate.refusalReason() == null
                    && !COMPLEMENT.equals(predictedOrigin(naming, candidate.path()))) {
                kinds.add(candidate.kind());
            }
        }
        return kinds;
    }

    static String predictedOrigin(Path root, String relativePath) {
        return predictedOrigin(NamingIndex.of(root), relativePath);
    }

    /**
     * The origin the post-change resolver is predicted to assign, from the NAMING question alone.
     * See the six-row table in {@code plan.md} Phase A1.
     */
    static String predictedOrigin(NamingIndex index, String relativePath) {
        Set<String> mavenModules = index.maven();
        Set<String> gradleModules = index.gradle();
        Set<String> componentModules = index.component();
        String owner = ownerDirectory(relativePath);
        for (String origin : ORIGIN_ORDER) {
            switch (origin) {
                case MAVEN -> {
                    if (mavenModules.contains(owner)) {
                        return MAVEN;
                    }
                }
                case GRADLE -> {
                    if (gradleModules.contains(owner)) {
                        return GRADLE;
                    }
                }
                case COMPONENT -> {
                    if (componentModules.contains(owner)) {
                        return COMPONENT;
                    }
                }
                default -> {
                    return COMPLEMENT;
                }
            }
        }
        return COMPLEMENT;
    }

    /** The module directory that owns a conventional path — its `src/...` tail removed. */
    private static String ownerDirectory(String relativePath) {
        for (String tail : ConventionalSourceLayout.conventionalTails()) {
            if (relativePath.equals(tail)) {
                return "";
            }
            if (relativePath.endsWith("/" + tail)) {
                return relativePath.substring(0, relativePath.length() - tail.length() - 1);
            }
        }
        return relativePath;
    }

    /**
     * Directories a pom names. The ROOT project is included only when the root pom declares NO
     * {@code <modules>} (FR-010a); an aggregator root's own directories are left to the complement
     * (FR-010b). That asymmetry is the row a naive chain-membership reading gets wrong.
     */
    private static Set<String> mavenNamedDirectories(Path root) {
        Set<String> named = new LinkedHashSet<>();
        Path rootPom = root.resolve("pom.xml");
        if (!Files.isRegularFile(rootPom)) {
            return named;
        }
        List<String> declared = declaredModules(rootPom);
        if (declared.isEmpty()) {
            named.add("");
            return named;
        }
        collectMavenModules(root, "", declared, named);
        return named;
    }

    private static void collectMavenModules(Path root, String parentPath, List<String> modules,
            Set<String> named) {
        for (String module : modules) {
            String path = parentPath.isEmpty() ? module : parentPath + "/" + module;
            if (!named.add(path)) {
                continue;
            }
            Path pom = root.resolve(path).resolve("pom.xml");
            if (Files.isRegularFile(pom)) {
                collectMavenModules(root, path, declaredModules(pom), named);
            }
        }
    }

    private static List<String> declaredModules(Path pom) {
        List<String> modules = new ArrayList<>();
        try {
            // Strip XML comments first. A commented-out <module> is not a declaration, and the
            // production detector — which parses XML rather than scanning text — does not see one.
            // Measured on karaf and roller: both carry `<!-- <module>x</module> -->`, and without
            // this the census predicted `maven-inferred` for four directories the resolver correctly
            // assigned `filesystem-complement`.
            String xml = COMMENT.matcher(Files.readString(pom)).replaceAll("");
            Matcher matcher = Pattern.compile("<module>\\s*([^<]+?)\\s*</module>").matcher(xml);
            while (matcher.find()) {
                modules.add(matcher.group(1).trim());
            }
        } catch (IOException ignored) {
            // A pom the census cannot read names nothing; the resolver will diagnose it.
        }
        return modules;
    }

    /**
     * Directories a settings file names. Each settings file at or below the root is parsed against
     * <b>its own directory</b> (FR-008a) — the spec-gate Critical — and the results are unioned.
     */
    private static Set<String> gradleNamedDirectories(Path root) {
        Set<String> named = new LinkedHashSet<>();
        for (Path settings : locateSettings(root)) {
            String base = relative(root, settings.getParent());
            for (String project : includedProjects(settings)) {
                named.add(base.isEmpty() ? project : base + "/" + project);
            }
        }
        return named;
    }

    private static List<Path> locateSettings(Path root) {
        List<Path> found = new ArrayList<>();
        locateSettings(root, root, found);
        found.sort(Comparator.comparing(path -> relative(root, path)));
        return found;
    }

    private static void locateSettings(Path root, Path dir, List<Path> found) {
        for (String name : SETTINGS_FILES) {
            Path candidate = dir.resolve(name);
            if (Files.isRegularFile(candidate)) {
                found.add(candidate);
            }
        }
        try (var stream = Files.list(dir)) {
            for (Path child : stream.filter(c -> Files.isDirectory(c, LinkOption.NOFOLLOW_LINKS))
                    .sorted().toList()) {
                String relative = relative(root, child);
                if (ConventionalSourceLayout.prunable(relative)) {
                    continue;
                }
                locateSettings(root, child, found);
            }
        } catch (IOException ignored) {
            // Unreadable subtree: names nothing.
        }
    }

    private static List<String> includedProjects(Path settings) {
        List<String> projects = new ArrayList<>();
        try {
            for (String raw : Files.readAllLines(settings)) {
                String line = raw.trim();
                if (!line.startsWith("include")) {
                    continue;
                }
                Matcher matcher = QUOTED.matcher(line);
                while (matcher.find()) {
                    String project = matcher.group(1).trim();
                    while (project.startsWith(":")) {
                        project = project.substring(1);
                    }
                    project = project.replace(':', '/');
                    if (!project.isBlank()) {
                        projects.add(project);
                    }
                }
            }
        } catch (IOException ignored) {
            // Unreadable settings file: names nothing.
        }
        return projects;
    }

    private static Set<String> componentNamedDirectories(Path root) {
        Set<String> named = new LinkedHashSet<>();
        for (String container : COMPONENT_CONTAINERS) {
            Path dir = root.resolve(container);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (var stream = Files.list(dir)) {
                stream.filter(Files::isDirectory).sorted()
                        .forEach(component -> named.add(container + "/" + component.getFileName()));
            } catch (IOException ignored) {
                // Unreadable container: names nothing.
            }
        }
        return named;
    }

    // ---- the corpus row ---------------------------------------------------------------------

    static CorpusCensus census(Path corpusRoot) {
        Path root = corpusRoot.toAbsolutePath().normalize();
        List<Candidate> candidates = scanUnpruned(root);

        Map<String, Integer> onDisk = new TreeMap<>();
        candidates.stream().filter(c -> c.refusalReason() == null)
                .forEach(c -> onDisk.merge(c.kind(), 1, Integer::sum));

        Map<String, Integer> today = new TreeMap<>();
        Set<String> resolvedPaths = new LinkedHashSet<>();
        Map<String, String> actualOriginByPath = new LinkedHashMap<>();
        new ProjectProfileResolver(new MavenProjectRootDetector()).resolve(root, null).roots()
                .forEach(resolved -> {
                    today.merge(resolved.origin() + "/" + resolved.kind().name(), 1, Integer::sum);
                    resolvedPaths.add(resolved.path());
                    actualOriginByPath.put(resolved.path(), resolved.origin());
                });

        NamingIndex naming = NamingIndex.of(root);
        List<Misprediction> mispredictions = actualOriginByPath.entrySet().stream()
                .filter(e -> !predictedOrigin(naming, e.getKey()).equals(e.getValue()))
                .map(e -> new Misprediction(e.getKey(), predictedOrigin(naming, e.getKey()), e.getValue()))
                .sorted(Comparator.comparing(Misprediction::path))
                .toList();
        Set<String> namedKinds = namedKinds(naming, candidates);
        List<DeltaRow> delta = candidates.stream()
                .filter(c -> c.refusalReason() == null)
                .filter(c -> published(naming, namedKinds, c.path(),
                        ConventionalSourceLayout.kindOf(c.path()).orElseThrow()))
                .filter(c -> !resolvedPaths.contains(c.path()))
                .map(c -> new DeltaRow(c.path(), c.kind(), predictedOrigin(naming, c.path())))
                .toList();

        List<Candidate> refused = candidates.stream()
                .filter(c -> c.refusalReason() != null).toList();

        return new CorpusCensus(root.getFileName().toString(), Map.copyOf(today), Map.copyOf(onDisk),
                delta, refused, prunedInProduction(candidates),
                Files.isRegularFile(root.resolve("retrieval-profile.yml")), mispredictions);
    }

    private static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }
}
