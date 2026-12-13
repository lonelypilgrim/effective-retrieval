package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 349 (FR-003, FR-013..FR-018) — the ONE candidate-qualification predicate, shared by the
 * filesystem complement scanner, by {@link ProjectRootInventory}'s nested-set refusal, and by the
 * corpus census (FR-001a).
 *
 * <p><b>Why one predicate and not two.</b> Features 346 and 348 both established the rule the hard
 * way: a census that re-implements production's decision is not evidence about production. The
 * census may differ in how it <i>traverses</i> — it walks unpruned so it can size the population
 * production prunes away (FR-026b path 3) — but every accept/refuse <i>decision</i> comes from here.
 *
 * <p><b>Exactly four tails qualify.</b> Kotlin, Groovy, Scala, Android build variants and Bazel's
 * {@code java/} + {@code javatests/} do not: each carries its own ambiguity and each would change
 * what "conventional" means. The measured consequence is stated rather than hidden — {@code gerrit}
 * (4,136 Java files, Bazel) and {@code opencms-core} (4,362 Java files, {@code src/} + {@code
 * src-gwt/} + {@code src-modules/}) resolve zero roots before this feature and zero after it.
 *
 * @since 349
 */
final class ConventionalSourceLayout {

    /** Refusal reasons this predicate can return. Closed set (FR-012's sibling for reasons). */
    static final String WORKSPACE_METADATA = "workspace_metadata";
    static final String HIDDEN_COMPONENT = "hidden_component";
    static final String GENERATED_OR_BUILD_OUTPUT = "generated_or_build_output";
    static final String SYMLINK_ESCAPES_PROJECT_ROOT = "symlink_escapes_project_root";
    static final String NESTED_UNDER_SOURCE_ROOT = "nested_under_source_root";

    private static final Set<String> REFUSAL_REASONS = Set.of(
            WORKSPACE_METADATA, HIDDEN_COMPONENT, GENERATED_OR_BUILD_OUTPUT,
            SYMLINK_ESCAPES_PROJECT_ROOT, NESTED_UNDER_SOURCE_ROOT);

    /** The workspace directory ER writes into its own project roots. */
    private static final String WORKSPACE_DIR = ".effective-retrieval";

    /**
     * Build-output segment names. {@code target} and {@code out} are new to the SHARED predicate:
     * today {@code MavenProjectRootDetector} refuses only {@code target} and the Gradle/Component
     * detectors refuse only {@code build}/{@code generated*}. Measured before unifying them —
     * across camel, cxf, nifi, karaf, fineract, pulsar, sonarqube, ofbiz-framework, liferay-portal
     * and dhis2-core there are ZERO conventional directories under any of these segments on a clean
     * checkout, so the unification cannot drop a currently-resolved root. On a dirty checkout it
     * would, and refusing them is the correct outcome.
     */
    private static final Set<String> BUILD_OUTPUT_SEGMENTS = Set.of("build", "target", "out");

    /** Tail → kind, in a deterministic order. The map IS the definition of "conventional". */
    private static final Map<String, ProjectProfileRootKind> TAILS = tails();

    private static Map<String, ProjectProfileRootKind> tails() {
        Map<String, ProjectProfileRootKind> map = new LinkedHashMap<>();
        map.put("src/main/java", ProjectProfileRootKinds.JAVA_SOURCE);
        map.put("src/test/java", ProjectProfileRootKinds.JAVA_TEST);
        map.put("src/main/resources", ProjectProfileRootKinds.RESOURCE_MAIN);
        map.put("src/test/resources", ProjectProfileRootKinds.RESOURCE_TEST);
        return Map.copyOf(map);
    }

    private ConventionalSourceLayout() {
    }

    /** The four conventional path tails. Closed set, asserted by test. */
    static Set<String> conventionalTails() {
        return TAILS.keySet();
    }

    /**
     * The conventional child directory for a kind, in a deterministic order — the SAME map
     * {@link #kindOf} reads. Every detector derives its child paths from here rather than repeating
     * the string literals, so "the four conventional tails" has exactly one definition.
     *
     * <p>This was not true when the predicate first landed: {@code GradleProjectRootDetector},
     * {@code ComponentLayoutRootDetector} and {@code MavenProjectRootDetector} each hardcoded
     * {@code "src/test/java"} and friends. Sabotage exposed it — deleting {@code src/test/java} from
     * this class left a JUnit extraction test green, because the Gradle detector attached the root
     * from its own copy of the literal. Two definitions of one rule is one definition too many.
     */
    static Map<ProjectProfileRootKind, String> directoriesByKind() {
        Map<ProjectProfileRootKind, String> byKind = new LinkedHashMap<>();
        TAILS.forEach((tail, kind) -> byKind.put(kind, tail));
        return Map.copyOf(byKind);
    }

    /** The kinds, in attachment order, so an emitted root list never depends on map iteration. */
    static List<ProjectProfileRootKind> kindOrder() {
        return List.copyOf(TAILS.values());
    }

    /**
     * Feature 349 (FR-003a) — whether a COMPLEMENT-derived root of {@code kind} is published, given
     * the kinds the named detectors already published.
     *
     * <p>This is the second half of the publication rule and it lives here, beside the first half, so
     * the census and the resolver ask ONE predicate rather than two copies (FR-001a). An earlier cut
     * had the resolver filter after the scan while the census accepted everything, and the agreement
     * test re-implemented the filter — a comparison that cannot catch drift between them.
     *
     * <p>Java kinds are always published: they are what this feature exists to recover. A resource
     * kind is published only when a named detector already published it, because feature 099 makes
     * resolved {@code sourceRoots} <b>replace</b> a plugin's default roots and several config plugins
     * default to the whole tree.
     */
    static boolean publishesComplementRoot(ProjectProfileRootKind kind, Set<String> namedKinds) {
        return kind.name().startsWith("java.") || namedKinds.contains(kind.name());
    }

    /** Every refusal reason this predicate can return. Closed set, asserted by test. */
    static Set<String> refusalReasons() {
        return REFUSAL_REASONS;
    }

    /**
     * The root kind for a project-root-relative, {@code /}-normalised directory path, or empty when
     * the path is not one of the four conventional shapes. A bare {@code src/} is NOT conventional
     * (FR-016), and neither is a package directory <i>inside</i> a conventional root.
     */
    static Optional<ProjectProfileRootKind> kindOf(String relativePath) {
        String normalized = normalize(relativePath);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        for (Map.Entry<String, ProjectProfileRootKind> entry : TAILS.entrySet()) {
            if (endsWithSegments(normalized, entry.getKey())) {
                return Optional.of(entry.getValue());
            }
        }
        return Optional.empty();
    }

    /**
     * The refusal reason for a path, or empty when it is acceptable. This method never answers
     * {@link #NESTED_UNDER_SOURCE_ROOT} — nesting is a property of a candidate <i>set</i>, not of a
     * single path, and is decided by {@link #isNestedUnder(String, String)} at merge time.
     */
    static Optional<String> refusalReason(String relativePath) {
        String normalized = normalize(relativePath);
        for (String segment : normalized.split("/")) {
            if (WORKSPACE_DIR.equals(segment)) {
                return Optional.of(WORKSPACE_METADATA);
            }
            if (segment.startsWith(".") && !segment.isEmpty()) {
                return Optional.of(HIDDEN_COMPONENT);
            }
            if (BUILD_OUTPUT_SEGMENTS.contains(segment) || segment.startsWith("generated")) {
                return Optional.of(GENERATED_OR_BUILD_OUTPUT);
            }
        }
        return Optional.empty();
    }

    /**
     * True when {@code candidate} lies STRICTLY below {@code other}, compared SEGMENT-WISE.
     *
     * <p>The segment-wise part is load-bearing: a raw {@code String.startsWith} would report
     * {@code a/src/main/javax} as nested under {@code a/src/main/java}, silently deleting a real
     * root. The rule is a property of the candidate set and holds in either visit order (FR-014),
     * which is asserted by feeding the same set in both directions rather than trusting a sort.
     */
    static boolean isNestedUnder(String candidate, String other) {
        List<String> child = List.of(normalize(candidate).split("/"));
        List<String> parent = List.of(normalize(other).split("/"));
        if (child.size() <= parent.size()) {
            return false;
        }
        return child.subList(0, parent.size()).equals(parent);
    }

    /**
     * True when the walk must NOT descend into this directory (FR-026, FR-026a): it is refused, or
     * it is itself an accepted conventional directory.
     *
     * <p>Pruning at an accepted candidate is sound even before precedence is known, because
     * everything below a conventional directory is refused by FR-014 whether that directory ends up
     * {@code filesystem-complement} or {@code maven-inferred} — precedence changes the surviving
     * root's origin, never whether its descendants are eligible. Measured figures are in
     * {@code measurements/walk-cost.md}, not repeated here — the numbers first written into this
     * javadoc were estimates the measurement withdrew.
     */
    static boolean prunable(String relativePath) {
        return refusalReason(relativePath).isPresent() || kindOf(relativePath).isPresent();
    }

    private static String normalize(String path) {
        if (path == null) {
            return "";
        }
        String slashed = path.replace('\\', '/');
        while (slashed.startsWith("./")) {
            slashed = slashed.substring(2);
        }
        while (slashed.endsWith("/")) {
            slashed = slashed.substring(0, slashed.length() - 1);
        }
        return slashed;
    }

    private static boolean endsWithSegments(String path, String tail) {
        if (!path.endsWith(tail)) {
            return false;
        }
        int boundary = path.length() - tail.length();
        return boundary == 0 || path.charAt(boundary - 1) == '/';
    }
}
