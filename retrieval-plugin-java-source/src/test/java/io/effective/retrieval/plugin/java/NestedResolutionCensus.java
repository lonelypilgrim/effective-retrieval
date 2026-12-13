package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 346 (ROADMAP #204) — the nested-resolution census.
 *
 * <p><b>Why this exists.</b> The ROADMAP row's sizing figures came from a 2026-08-16 memo that is not
 * on disk and not in git. They are unreproduced, this feature carries none of them, and this class
 * replaces them.
 *
 * <h2>Two oracles, and they must never be confused</h2>
 *
 * <table>
 *   <tr><th>Column</th><th>Oracle</th></tr>
 *   <tr><td>resolves / refused today</td><td>the <b>shipping</b> {@link TypeResolver}, unmodified</td></tr>
 *   <tr><td>every bucket</td><td>{@link JavaTypeScope} — the <b>new</b> rule</td></tr>
 *   <tr><td>retarget</td><td><b>both</b>, diffed</td></tr>
 * </table>
 *
 * <p>Classifying today's outcomes through the new predicate would empty the enclosing-scope refusal
 * bucket — those references <i>resolve</i> under the new rule, so they would not appear as refusals at
 * all — and would mis-fire both drop bars while hiding every retarget.
 *
 * <p><b>One-shot window.</b> This must run BEFORE {@link TypeResolver} is wired to
 * {@link JavaTypeScope}. After that the "today" oracle no longer exists.
 *
 * <p>Not a test: it carries no assertions and is gated on a system property naming the corpus roots,
 * so a normal build never runs it. Its classifier is pinned to the production cut by
 * {@link NestedResolutionCensusTest}, which needs no corpus.
 */
final class NestedResolutionCensus {

    /** One reference: a supertype or interface name written in a type's header. */
    record Reference(String corpus, String file, Integer line, String declaringFqn, String written,
            String erased, String bucket, String oldTargetId, String newTargetId) {

        boolean isRetarget() {
            return oldTargetId != null && !oldTargetId.equals(newTargetId);
        }

        /**
         * A reference the new rule resolves and the baseline did not.
         *
         * <p>These are structurally invisible to {@link #isRetarget()}, which needs an old target to
         * diff against — so the FR-004 enumeration cannot see a single one of them. That makes them the
         * population where a NEW false edge could hide, and it is why they are enumerated and sampled
         * separately rather than being assumed correct because the retarget list was short.
         */
        boolean isNewResolution() {
            return oldTargetId == null && newTargetId != null;
        }
    }

    /** Bucket names — the closed set from `data-model.md`, in precedence order. */
    static final String ENCLOSING_SCOPE = "enclosing-scope";
    static final String INHERITED_MEMBER = "inherited-member";
    static final String OWN_MEMBER = "own-member";
    static final String AMBIGUOUS = "ambiguous";
    static final String UNDECIDABLE = "undecidable";
    static final String NO_CANDIDATE = "no-candidate";
    static final String DOTTED_RECOVERABLE = "dotted-recoverable";
    static final String DOTTED_NON_RECOVERABLE = "dotted-non-recoverable";
    /** Not a refusal at all — resolved today. Kept so every reference lands in exactly one bucket. */
    static final String RESOLVED_TODAY = "resolved-today";

    private static final int MAX_ANCESTOR_WALK = 64;

    /**
     * The "before" oracle, supplied rather than assumed.
     *
     * <p>It is a parameter because it is <b>perishable</b>. The census's whole purpose was an
     * old-versus-new diff, and the "old" side stopped existing the moment {@link TypeResolver} was
     * wired to {@link JavaTypeScope} — a one-shot measurement window that the committed census report
     * is the durable record of. Making the baseline explicit says so in the type system instead of
     * leaving a silently degenerate diff that always reports zero changes and looks like a clean bill
     * of health.
     *
     * <p>Post-fix the runner passes the current resolver, so a re-run must report <b>zero</b>
     * retargets — which is exactly the SC-005 check. Unit tests pass baselines they control.
     */
    @FunctionalInterface
    interface Baseline {
        /** The artifact this reference resolved to before the change, or null if it did not resolve. */
        Artifact resolve(Artifact declaring, String writtenName);

        /** A baseline that resolves nothing — every reference is then bucketed by the new rule. */
        static Baseline refusesEverything() {
            return (declaring, writtenName) -> null;
        }
    }

    private final String corpusName;
    private final JavaCallProjectIndex index;
    private final JavaTypeScope scope;
    private final Baseline baseline;
    private final List<Artifact> types;

    NestedResolutionCensus(String corpusName, List<Artifact> artifacts, Baseline baseline) {
        this.corpusName = corpusName;
        this.index = JavaCallProjectIndex.from(artifacts);
        this.scope = new JavaTypeScope(index);
        this.baseline = baseline;
        this.types = artifacts.stream().filter(NestedResolutionCensus::isType).toList();
    }

    /**
     * Extract a corpus and build a census over it.
     *
     * <p><b>Source roots are discovered, not assumed.</b> With no project profile the extractor falls
     * back to a single {@code src/main/java} under the project root — which does not exist in a
     * multi-module checkout, so every count comes back <b>zero</b>. That is a false zero, and a census
     * that can publish one is worse than no census: it reports "nothing to fix" in the exact shape of
     * a real result. This walks the tree for every {@code src/main/java} and {@code src/test/java} and
     * declares them all, and {@link #requireNonEmpty} refuses to return a census with no types at all.
     */
    static NestedResolutionCensus over(String corpusName, Path root) throws IOException {
        List<String> mainRoots = new ArrayList<>();
        List<String> testRoots = new ArrayList<>();
        try (var walk = Files.walk(root, 12)) {
            walk.filter(Files::isDirectory).forEach(dir -> {
                String relative = root.relativize(dir).toString();
                if (relative.endsWith("src/main/java")) {
                    mainRoots.add(relative);
                } else if (relative.endsWith("src/test/java")) {
                    testRoots.add(relative);
                }
            });
        }
        Map<String, List<String>> sourceRoots = new LinkedHashMap<>();
        sourceRoots.put("java.source", List.copyOf(mainRoots));
        sourceRoots.put("java.test", List.copyOf(testRoots));
        ProjectProfile profile = new ProjectProfile(corpusName, root, List.of(), List.of(), Map.of(),
                List.of(), sourceRoots, "census");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(root, profile, path -> true).artifacts();
        JavaCallProjectIndex index = JavaCallProjectIndex.from(artifacts);
        TypeResolver resolver = new TypeResolver(index);
        Baseline baseline = (declaring, written) -> {
            TypeResolver.Resolution resolution = resolver.resolve(declaring, written);
            return resolution == null ? null : resolution.target();
        };
        return new NestedResolutionCensus(corpusName, artifacts, baseline)
                .requireNonEmpty(mainRoots.size());
    }

    /**
     * Refuse to be a false zero. An empty corpus is never a legitimate census result here — every
     * corpus in the set is a Java project — so an empty extraction means the roots were not found, and
     * reporting it as "0 in every bucket" would look exactly like "nothing to fix".
     */
    private NestedResolutionCensus requireNonEmpty(int discoveredRoots) {
        if (types.isEmpty()) {
            throw new IllegalStateException("census extracted ZERO types from " + corpusName
                    + " (" + discoveredRoots + " discovered source roots) — this is a false zero, "
                    + "not a result; fix root discovery before reporting anything");
        }
        return this;
    }

    private static boolean isType(Artifact artifact) {
        String kind = artifact.kind();
        return "java.class".equals(kind) || "java.interface".equals(kind)
                || "java.enum".equals(kind) || "java.record".equals(kind)
                || "java.annotation".equals(kind);
    }

    /**
     * How many indexed types carry ASM-enriched supertype fields. The bytecode branch is applied to
     * the "today" side but not to the "new" side, so the two are only comparable when this is zero —
     * which it is on an unbuilt checkout. Reported rather than assumed.
     */
    int typesWithEnrichedSupertypes() {
        return (int) types.stream().filter(t ->
                t.fields().get(JavaArtifactFields.ENRICHED_SUPER_TYPE) != null
                        || t.fields().get(JavaArtifactFields.ENRICHED_INTERFACES) != null).count();
    }

    int typeCount() {
        return types.size();
    }

    /** Classify every source-written supertype and interface name in the corpus. */
    List<Reference> classify() {
        List<Reference> out = new ArrayList<>();
        for (Artifact declaring : types) {
            for (String written : writtenSupertypeNames(declaring)) {
                out.add(classify(declaring, written));
            }
        }
        return out;
    }

    private static List<String> writtenSupertypeNames(Artifact type) {
        List<String> names = new ArrayList<>();
        Object superclass = type.fields().get(JavaArtifactFields.SUPERCLASS);
        if (superclass instanceof String s && !s.isBlank()) {
            names.add(s);
        }
        if (type.fields().get(JavaArtifactFields.INTERFACES) instanceof List<?> interfaces) {
            interfaces.stream().map(String::valueOf).filter(n -> !n.isBlank()).forEach(names::add);
        }
        return names;
    }

    private Reference classify(Artifact declaring, String written) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(
                JavaCallProjectIndex.normalizeType(written));
        Artifact today = baseline.resolve(declaring, written);
        Artifact tomorrow = scope.resolveSourceBranch(declaring, erased, true);
        String oldId = today == null ? null : today.id();
        String newId = tomorrow == null ? null : tomorrow.id();
        String bucket = today != null
                ? RESOLVED_TODAY
                : refusalBucket(declaring, erased, tomorrow);
        return new Reference(corpusName, declaring.sourceLocation(), lineOf(declaring),
                declaring.qualifiedName(), written, erased, bucket, oldId, newId);
    }

    private static Integer lineOf(Artifact declaring) {
        return declaring.evidence().isEmpty() ? null : declaring.evidence().get(0).lineStart();
    }

    /**
     * The refusal buckets, assigned by the precedence in spec Story 1 AS2. Bucket boundaries are cut by
     * the NEW rule ({@link JavaTypeScope}) throughout — the same cut the code will ship.
     */
    private String refusalBucket(Artifact declaring, String erased, Artifact tomorrow) {
        if (erased.contains(".")) {
            // A dotted name never enters simple-name resolution, so it is its own disjoint population.
            return tomorrow != null ? DOTTED_RECOVERABLE : DOTTED_NON_RECOVERABLE;
        }
        List<Artifact> candidates = index.typesBySimpleName(erased);
        if (candidates.isEmpty()) {
            return NO_CANDIDATE;
        }
        // (1) The fix decides it, and it decides it through the enclosing arm. This is the population
        //     Story 2 moves — counted here even when today's rule refused it for ambiguity.
        if (tomorrow != null && isEnclosingReachable(declaring, tomorrow)) {
            return ENCLOSING_SCOPE;
        }
        // (2) Legal Java the fix deliberately does NOT implement (FR-011a). The census may walk
        //     supertypes because it is not itself resolving them — that reentrancy is exactly why the
        //     resolver must not.
        if (candidates.stream().anyMatch(c -> isMemberOfAnAncestorOf(declaring, c))) {
            return INHERITED_MEMBER;
        }
        // (3) A member of the WRITER itself: not in header scope, stays refused (FR-006a). Counted as
        //     an unchanged refusal and never as recall this feature recovers.
        if (candidates.stream().anyMatch(c ->
                JavaTypeScope.enclosingFqn(c).equals(declaring.qualifiedName()))) {
            return OWN_MEMBER;
        }
        // (4) Two or more still reachable at the minimum depth after the fix — the honesty path.
        if (candidates.stream().filter(c -> JavaTypeScope.depth(declaring, c) != JavaTypeScope.UNREACHABLE)
                .count() >= 2) {
            return AMBIGUOUS;
        }
        return UNDECIDABLE;
    }

    private static boolean isEnclosingReachable(Artifact declaring, Artifact candidate) {
        int depth = JavaTypeScope.depth(declaring, candidate);
        return depth != JavaTypeScope.UNREACHABLE && depth != JavaTypeScope.PACKAGE_OR_IMPORT;
    }

    /**
     * Is {@code candidate} a member type inherited by {@code declaring}? Bounded, visited-set walk.
     *
     * <p>The walk is seeded with the declaring type <b>and every type that lexically encloses it</b>,
     * not the declaring type alone. A name written inside {@code Sub.Child} is in scope if {@code Sub}
     * inherits a member of that name — the enclosing class's hierarchy is what puts it there, and
     * seeding only {@code Child} would misfile the whole bucket as undecidable.
     */
    private boolean isMemberOfAnAncestorOf(Artifact declaring, Artifact candidate) {
        String candidateEnclosing = JavaTypeScope.enclosingFqn(candidate);
        if (candidateEnclosing.isEmpty()) {
            return false;
        }
        Set<String> visited = new LinkedHashSet<>();
        List<Artifact> frontier = new ArrayList<>(List.of(declaring));
        for (String enclosing : JavaTypeScope.enclosingChain(declaring)) {
            index.type(enclosing).ifPresent(frontier::add);
        }
        int guard = 0;
        while (!frontier.isEmpty() && guard++ < MAX_ANCESTOR_WALK) {
            List<Artifact> next = new ArrayList<>();
            for (Artifact current : frontier) {
                for (String superFqn : index.supertypeFqns(current)) {
                    if (!visited.add(superFqn)) {
                        continue;
                    }
                    if (superFqn.equals(candidateEnclosing)) {
                        return true;
                    }
                    index.type(superFqn).ifPresent(next::add);
                }
            }
            frontier = next;
        }
        return false;
    }

    /** Bucket totals in a stable, reportable order. */
    static Map<String, Integer> tally(List<Reference> references) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String bucket : List.of(RESOLVED_TODAY, ENCLOSING_SCOPE, INHERITED_MEMBER, OWN_MEMBER,
                AMBIGUOUS, UNDECIDABLE, NO_CANDIDATE, DOTTED_RECOVERABLE, DOTTED_NON_RECOVERABLE)) {
            counts.put(bucket, 0);
        }
        for (Reference reference : references) {
            counts.merge(reference.bucket(), 1, Integer::sum);
        }
        return counts;
    }
}
