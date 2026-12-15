package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class ProjectProfileResolver {

    /**
     * Feature 349 (FR-012) — the CLOSED origin vocabulary. {@code fallback} is retained for
     * compatibility (FR-023) and is never produced (FR-022b); the closed-set test asserts the
     * vocabulary, and a separate test asserts no resolution emits a root carrying it.
     */
    static final java.util.Set<String> ORIGINS = java.util.Set.of(
            "explicit", "profile", "maven-inferred", "gradle-inferred", "component-inferred",
            FilesystemComplementRootDetector.ORIGIN, "fallback");

    /** FR-019a: the bounded sample size for build-file directories that contributed no root. */
    static final int EMPTY_MODULE_SAMPLE_CAP = 10;

    private final MavenProjectRootDetector mavenProjectRootDetector;
    private final GradleProjectRootDetector gradleProjectRootDetector;
    private final ComponentLayoutRootDetector componentLayoutRootDetector;
    private final ProjectDirectoryScan projectDirectoryScan;
    private final SettingsFileLocator settingsFileLocator = new SettingsFileLocator();
    private final FilesystemComplementRootDetector complementRootDetector =
            new FilesystemComplementRootDetector();
    private final PackageDeclarationRootDetector packageDeclarationRootDetector =
            new PackageDeclarationRootDetector();

    public ProjectProfileResolver(MavenProjectRootDetector mavenProjectRootDetector) {
        this(mavenProjectRootDetector, new GradleProjectRootDetector(), new ComponentLayoutRootDetector());
    }

    public ProjectProfileResolver(
            MavenProjectRootDetector mavenProjectRootDetector,
            GradleProjectRootDetector gradleProjectRootDetector,
            ComponentLayoutRootDetector componentLayoutRootDetector
    ) {
        this(mavenProjectRootDetector, gradleProjectRootDetector, componentLayoutRootDetector,
                new ProjectDirectoryScan());
    }

    /**
     * Feature 349: the scan is injectable so a test can COUNT its invocations. "We only walk once"
     * is otherwise a claim nothing checks, and counting calls to a static JDK method has no
     * observable at all.
     */
    ProjectProfileResolver(
            MavenProjectRootDetector mavenProjectRootDetector,
            GradleProjectRootDetector gradleProjectRootDetector,
            ComponentLayoutRootDetector componentLayoutRootDetector,
            ProjectDirectoryScan projectDirectoryScan
    ) {
        this.mavenProjectRootDetector = Objects.requireNonNull(mavenProjectRootDetector, "mavenProjectRootDetector");
        this.gradleProjectRootDetector = Objects.requireNonNull(gradleProjectRootDetector,
                "gradleProjectRootDetector");
        this.componentLayoutRootDetector = Objects.requireNonNull(componentLayoutRootDetector,
                "componentLayoutRootDetector");
        this.projectDirectoryScan = Objects.requireNonNull(projectDirectoryScan, "projectDirectoryScan");
    }

    public ResolvedProjectProfile resolve(Path projectRoot, ProjectProfile configuredProfile) {
        ProjectProfile base = configuredProfile == null
                ? new ProjectProfile("default", projectRoot, List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "default")
                : configuredProfile;
        // Feature 098 (FR-005): always auto-detect, THEN overlay per-kind overrides from the profile.
        // (Replaces the old all-or-nothing "explicit roots win" branch.) Kinds absent from the profile
        // keep their auto-detected roots; named kinds are replaced and tagged origin="profile".
        Detection detection = autoDetect(projectRoot);
        if (base.sourceRoots().isEmpty()) {
            return new ResolvedProjectProfile(copyWithSourceRoots(base, detection.sourceRoots()),
                    detection.roots(), detection.diagnostics(), detection.pomVersionTuples());
        }
        return applyOverrides(base, detection);
    }

    private ResolvedProjectProfile applyOverrides(ProjectProfile base, Detection detection) {
        // Canonicalize override keys (java → java.source) so they line up with detection's keying.
        Map<String, List<String>> overrides = new LinkedHashMap<>();
        base.sourceRoots().forEach((key, paths) ->
                overrides.put(ProjectProfileRootKinds.canonicalName(key), List.copyOf(paths)));

        Map<String, List<String>> mergedSourceRoots = new LinkedHashMap<>(detection.sourceRoots());
        List<ProjectProfileRootResolver.ResolvedRoot> mergedRoots = new ArrayList<>();
        // Keep auto-detected roots for kinds the profile does NOT override.
        for (ProjectProfileRootResolver.ResolvedRoot root : detection.roots()) {
            if (!overrides.containsKey(root.kind().name())) {
                mergedRoots.add(root);
            }
        }
        List<Diagnostic> diagnostics = new ArrayList<>(detection.diagnostics());
        // Overlay each overridden kind: replace its source-root list and emit one INFO per kind.
        for (Map.Entry<String, List<String>> entry : overrides.entrySet()) {
            String kind = entry.getKey();
            List<String> paths = new ArrayList<>();
            for (String path : entry.getValue()) {
                if (path != null && !path.isBlank()) {
                    paths.add(path.trim());
                    mergedRoots.add(new ProjectProfileRootResolver.ResolvedRoot(
                            ProjectProfileRootKind.of(kind), kind, path.trim(), "profile", null, true, null));
                }
            }
            if (paths.isEmpty()) {
                mergedSourceRoots.remove(kind);
                continue;
            }
            mergedSourceRoots.put(kind, List.copyOf(paths));
            diagnostics.add(MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_OVERRIDDEN,
                    DiagnosticSeverity.INFO, "Source root(s) for kind '" + kind + "' overridden by profile.",
                    Map.of("kind", kind, "paths", List.copyOf(paths))));
        }
        mergedRoots.sort(Comparator.comparing(ProjectProfileRootResolver.ResolvedRoot::path));
        return new ResolvedProjectProfile(copyWithSourceRoots(base, Map.copyOf(mergedSourceRoots)),
                List.copyOf(mergedRoots), diagnostics, detection.pomVersionTuples());
    }

    /**
     * Feature 349 (FR-002, FR-002a) — ALL FOUR detectors run, unconditionally, over ONE directory
     * scan, and their inventories merge under FR-011's total order.
     *
     * <p><b>What changed and why.</b> This method used to return as soon as Maven produced any root,
     * so a repository with a root {@code pom.xml} and Gradle submodules never ran the Gradle detector
     * at all — rider (a) of ROADMAP #186. Worse, a repository whose build files sit one directory
     * down produced NOTHING and fell through to a single fabricated {@code src/main/java} root.
     * Measured before the change: {@code liferay-portal}, {@code dhis2-core}, {@code gerrit} and
     * {@code opencms-core} all resolved ZERO roots.
     *
     * <p><b>The terminal branch publishes no root</b> (FR-022b). It used to fabricate
     * {@code src/main/java} whenever that directory existed. An earlier draft of this feature claimed
     * that branch had become unreachable "because if the directory exists the complement resolved
     * it" — which is FALSE. The walk does not follow directory symlinks, so a `src/main/java` that
     * is a symlink is never entered and never becomes a candidate at all, while
     * {@code Files.isDirectory} (which DOES follow) still reports it as a directory. The inventory is
     * empty and the directory "exists" by the terminal branch's own test. A branch testing only
     * {@code Files.isDirectory} would then recreate exactly the path the scan never accepted,
     * re-admitting through the back door a directory containment keeps out. So it now emits a
     * diagnostic and nothing else.
     *
     * <p><b>Package-declaration recovery runs BEFORE that terminal branch, and is not gated on it.</b>
     * {@link PackageDeclarationRootDetector} adds a root for any Java file the scan visited that no
     * resolved {@code java.*} root covers. Gating it on an empty resolution was tried and was wrong
     * in the case it was written for: lombok's two {@code docker/shared/*}{@code /src/main/java}
     * fixtures resolve happily, so the inventory was never empty while 1,686 real sources under
     * {@code src/core} stayed unindexed. Recovery derives roots only from files this same scan
     * visited, so it re-admits nothing containment refused — the mistake described above.
     */
    private Detection autoDetect(Path projectRoot) {
        // ONE walk, three products. The locator and the empty-module record CONSUME these; neither
        // opens a walkFileTree of its own (FR-007c), which a test asserts by counting invocations.
        ProjectDirectoryScan.Result scan = projectDirectoryScan.scan(projectRoot);
        SettingsFileLocator.Result located = settingsFileLocator.locate(projectRoot, scan);

        MavenProjectRootDetector.MavenModuleInventory maven = mavenProjectRootDetector.detect(projectRoot);
        List<ProjectRootInventory> named = List.of(
                ProjectRootInventory.of(maven.modules(), maven.roots(), maven.diagnostics()),
                gradleProjectRootDetector.detect(projectRoot, located),
                componentLayoutRootDetector.detect(projectRoot));
        // Inventories are supplied in FR-011's total order, so `merge`'s first-wins dedupe implements
        // the contract — but the CONTRACT is the order, and the tests assert the outcome for a shared
        // directory rather than this argument sequence.
        List<ProjectRootInventory> inventories = new ArrayList<>(named);
        inventories.add(complementForKindsNamedDetectorsAlreadyPublish(named,
                complementRootDetector.detect(projectRoot, scan)));
        ProjectRootInventory merged = ProjectRootInventory.merge(projectRoot, inventories);

        List<Diagnostic> diagnostics = new ArrayList<>(merged.diagnostics());
        List<String> emptyModules = emptyModuleDirectories(scan, merged);

        // Recover roots for Java sources that NO resolved root covers. Additive and unconditional:
        // on lombok the complement resolves two `docker/shared/*/src/main/java` fixtures, so an
        // emptiness gate never fired while 1,686 real sources under `src/core` stayed unindexed.
        List<ProjectProfileRootResolver.ResolvedRoot> allRoots = new ArrayList<>(merged.roots());
        ProjectRootInventory recovered =
                packageDeclarationRootDetector.detect(projectRoot, scan, merged.roots());
        if (!recovered.roots().isEmpty()) {
            allRoots.addAll(recovered.roots());
            Map<String, Object> recoveredDetails = new LinkedHashMap<>();
            recoveredDetails.put("rootCount", recovered.roots().size());
            recoveredDetails.put("origin", PackageDeclarationRootDetector.ORIGIN);
            recoveredDetails.put("roots", recovered.roots().stream()
                    .map(ProjectProfileRootResolver.ResolvedRoot::path).sorted().toList());
            diagnostics.add(MavenProjectRootDetector.diagnostic(
                    ProfileDiagnosticCodes.SOURCE_ROOT_RECOVERED_FROM_PACKAGE,
                    DiagnosticSeverity.WARN,
                    "Java sources were found outside every resolved source root; roots were "
                            + "recovered from their package declarations.",
                    Map.copyOf(recoveredDetails)));
        }

        if (allRoots.isEmpty()) {
            diagnostics.add(terminalDiagnostic(projectRoot, scan, emptyModules));
            return new Detection(Map.of(), List.of(), diagnostics, maven.pomEvidence());
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("rootCount", allRoots.size());
        details.put("moduleCount", merged.modulePaths().size());
        details.put("originCounts", rootOriginCounts(allRoots));
        if (scan.partialWalk()) {
            // A truncated walk that still found SOME roots must say so. Attaching the flag only to
            // the terminal diagnostic would let a partial scan report an ordinary inferred result —
            // the same silent undercount feature 345 exists to stop.
            details.put("partialWalk", true);
        }
        putEmptyModuleRecord(details, emptyModules);
        diagnostics.add(MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_INFERRED,
                DiagnosticSeverity.INFO, "Source roots were inferred.", Map.copyOf(details)));
        return new Detection(sourceRootsByKind(allRoots), allRoots, diagnostics,
                maven.pomEvidence());
    }

    /**
     * Feature 349 — keeps every complement {@code java.*} root, and a complement {@code resource.*}
     * root ONLY when a named detector already published that kind.
     *
     * <p><b>Why this is conditional rather than a flat rule either way.</b> Feature 099 makes
     * resolved {@code sourceRoots} <b>replace</b> a plugin's built-in default roots, and several
     * config plugins default to the whole tree — {@code LiquibaseRetrievalPlugin} asks for
     * {@code RESOURCE_MAIN}/{@code RESOURCE_TEST}/{@code SQL_SOURCE} with default {@code List.of(".")}.
     *
     * <ul>
     *   <li><b>Publishing complement resource roots unconditionally</b> silently shrank discovery on
     *       projects that had no resource roots at all: Liquibase stopped finding a changelog outside
     *       {@code src/main/resources}. Caught by {@code PerPluginDeclaredEqualsEmittedTest}.</li>
     *   <li><b>Suppressing them unconditionally</b> over-corrected: on {@code fineract}, already
     *       scoped by 37 Gradle-inferred resource roots, it lost 6 Liquibase and 5 properties
     *       artifacts the complement had legitimately found.</li>
     * </ul>
     *
     * <p>The condition separates the two cases exactly: where a plugin would fall back to the whole
     * tree, nothing displaces it; where it is already scoped, the complement widens that scope.
     */
    private static ProjectRootInventory complementForKindsNamedDetectorsAlreadyPublish(
            List<ProjectRootInventory> named, ProjectRootInventory complement) {
        java.util.Set<String> namedKinds = named.stream()
                .flatMap(inventory -> inventory.roots().stream())
                .map(root -> root.kind().name())
                .collect(java.util.stream.Collectors.toSet());
        List<ProjectProfileRootResolver.ResolvedRoot> kept = complement.roots().stream()
                .filter(root -> ConventionalSourceLayout.publishesComplementRoot(root.kind(), namedKinds))
                .toList();
        return ProjectRootInventory.of(complement.modulePaths(), kept, complement.diagnostics());
    }

    /**
     * Feature 349 (FR-019) — directories carrying a build file that contributed no source root. The
     * difference between an honest empty and feature 345's lie.
     */
    private static List<String> emptyModuleDirectories(ProjectDirectoryScan.Result scan,
            ProjectRootInventory merged) {
        java.util.Set<String> owners = merged.roots().stream()
                .map(ProjectProfileRootResolver.ResolvedRoot::path)
                .map(ProjectProfileResolver::owningDirectory)
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
        return scan.buildFileDirectories().stream()
                .filter(directory -> !owners.contains(directory))
                .sorted()
                .toList();
    }

    private static String owningDirectory(String rootPath) {
        for (String tail : ConventionalSourceLayout.conventionalTails()) {
            if (rootPath.equals(tail)) {
                return "";
            }
            if (rootPath.endsWith("/" + tail)) {
                return rootPath.substring(0, rootPath.length() - tail.length() - 1);
            }
        }
        return rootPath;
    }

    /**
     * FR-019a — an unbounded scalar count plus a BOUNDED sample with truncation metadata and an
     * omitted count. {@code liferay-portal} carries 3,147 {@code build.gradle} files and {@code camel}
     * 718 poms; one diagnostic per directory would flood index-status. The count is never truncated —
     * only the sample is.
     */
    private static void putEmptyModuleRecord(Map<String, Object> details, List<String> emptyModules) {
        if (emptyModules.isEmpty()) {
            return;
        }
        details.put("emptyModuleCount", emptyModules.size());
        details.put("emptyModuleReason", "build_file_without_source_root");
        details.put("emptyModules", List.copyOf(
                emptyModules.subList(0, Math.min(EMPTY_MODULE_SAMPLE_CAP, emptyModules.size()))));
        boolean truncated = emptyModules.size() > EMPTY_MODULE_SAMPLE_CAP;
        details.put("emptyModulesTruncated", truncated);
        details.put("emptyModulesOmitted", truncated ? emptyModules.size() - EMPTY_MODULE_SAMPLE_CAP : 0);
    }

    /**
     * FR-022, FR-022a, FR-019c — the single terminal diagnostic. It fires ONLY when the complete
     * scan produced no roots at all, never merely because a root pom is absent, and it publishes no
     * root. It carries {@code missing_root_pom} iff it fires AND there is no root pom, and it carries
     * the FR-019a empty-module record when there is one — because {@code source_root_inferred} does
     * not fire here, so this is that record's only possible carrier in exactly the resolution that
     * needs it most.
     */
    private static Diagnostic terminalDiagnostic(Path projectRoot, ProjectDirectoryScan.Result scan,
            List<String> emptyModules) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("scanned", true);
        details.put("rootsFound", 0);
        details.put("directoriesScanned", scan.enteredDirectories().size());
        if (scan.partialWalk()) {
            details.put("partialWalk", true);
        }
        if (!Files.isRegularFile(projectRoot.resolve("pom.xml"))) {
            details.put("reason", "missing_root_pom");
        }
        putEmptyModuleRecord(details, emptyModules);
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                DiagnosticSeverity.WARN,
                "Root resolution scanned the project and found no conventional source directory.",
                Map.copyOf(details));
    }

    private record Detection(
            Map<String, List<String>> sourceRoots,
            List<ProjectProfileRootResolver.ResolvedRoot> roots,
            List<Diagnostic> diagnostics,
            List<MavenProjectRootDetector.PomVersionTuple> pomVersionTuples
    ) {
        private Detection {
            pomVersionTuples = List.copyOf(pomVersionTuples == null ? List.of() : pomVersionTuples);
        }
    }

    private ProjectProfile copyWithSourceRoots(ProjectProfile profile, Map<String, List<String>> sourceRoots) {
        return new ProjectProfile(profile.id(), profile.projectRoot(), profile.includePatterns(),
                profile.excludePatterns(), profile.pluginSettings(), profile.manualLinks(), sourceRoots,
                profile.profileHash(), profile.profileAbsent());
    }

    static Map<String, List<String>> sourceRootsByKind(List<ProjectProfileRootResolver.ResolvedRoot> roots) {
        Map<String, List<String>> sourceRoots = new LinkedHashMap<>();
        for (ProjectProfileRootResolver.ResolvedRoot root : roots) {
            if (root.included()) {
                sourceRoots.computeIfAbsent(root.kind().name(), ignored -> new ArrayList<>()).add(root.path());
            }
        }
        sourceRoots.replaceAll((ignored, values) -> List.copyOf(values));
        return Map.copyOf(sourceRoots);
    }

    private Map<String, Integer> rootOriginCounts(List<ProjectProfileRootResolver.ResolvedRoot> roots) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        roots.stream().filter(ProjectProfileRootResolver.ResolvedRoot::included)
                .map(ProjectProfileRootResolver.ResolvedRoot::origin)
                .sorted()
                .forEach(origin -> counts.merge(origin, 1, Integer::sum));
        return Map.copyOf(counts);
    }

    public record ResolvedProjectProfile(
            ProjectProfile profile,
            List<ProjectProfileRootResolver.ResolvedRoot> roots,
            List<Diagnostic> diagnostics,
            // Feature 122 (D2): generic pom version tuples read off the same Maven detect() DOM pass; empty
            // for non-Maven layouts. Threaded to the evidence pre-pass so poms are parsed exactly once.
            List<MavenProjectRootDetector.PomVersionTuple> pomVersionTuples
    ) {
        public ResolvedProjectProfile {
            profile = Objects.requireNonNull(profile, "profile");
            roots = List.copyOf(roots == null ? List.of() : roots);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
            pomVersionTuples = List.copyOf(pomVersionTuples == null ? List.of() : pomVersionTuples);
        }
    }
}
