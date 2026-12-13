package io.effective.retrieval.core.runtime.explain;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraverseDirection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 254 — classifies an EMPTY {@code traverse} result into exactly one {@link TraverseWhyNot}
 * code by evaluating the FR-003 ordered decision tree (first match wins) against the already-pinned
 * traversal snapshot. Lives in core-runtime and keys off the registered node-kind STRING
 * ({@code "java.class"}) — NEVER imports a plugin Java type (FR-003a / Principle I).
 *
 * <p>Invoked ONCE from {@link RetrievalService#traverseWithSnapshot} on the snapshot-bearing success
 * return, guarded by {@code result.paths().isEmpty() && snapshot != null}. Returns
 * {@link Optional#empty()} when paths are non-empty or no snapshot was pinned.
 */
public final class TraverseWhyNotClassifier {

    /** The registered node-kind string this classifier reasons about (matched as DATA, not a type). */
    private static final String JAVA_CLASS_KIND = "java.class";

    /** FR-003 rule 2 requires a METHOD id; matched as the registered kind STRING (Principle I, no plugin import). */
    private static final String JAVA_METHOD_KIND = "java.method";

    private TraverseWhyNotClassifier() {
    }

    public static Optional<TraverseWhyNot> classify(RetrievalService.TraverseQuery query,
                                                    RetrievalService.TraverseResult result,
                                                    GraphSnapshot snapshot) {
        if (query == null || result == null || snapshot == null) {
            return Optional.empty();
        }
        if (!result.paths().isEmpty()) {
            return Optional.empty();
        }
        String from = query.fromArtifactId();
        if (from == null || from.isBlank()) {
            return Optional.empty();
        }

        // Derive the effective endpoint (data-model.md "Where the resolved id comes from"):
        //   (i) exists outright → resolved id IS `from`;
        //  (ii) else candidates: 0 → rule 1; >=2 (& bare) → rule 2; 1 → that single candidate resolves.
        String resolved;
        if (snapshot.exists(from)) {
            resolved = from;
        } else {
            List<String> candidates = CandidateEnumerator.candidates(snapshot, from);
            if (candidates.isEmpty()) {
                return Optional.of(missingEndpoint(from));
            }
            if (candidates.size() >= 2 && allJavaMethod(snapshot, candidates)) {
                // `from` is necessarily bare here (CandidateEnumerator only returns matches for bare ids).
                // FR-003 rule 2 requires a METHOD id: only fire overloaded_method_id when EVERY ≥2 prefix
                // candidate is java.method kind (the kind STRING, mirroring rule-3's FR-003a check —
                // CandidateEnumerator is kind-agnostic, so a non-method overload-like prefix must NOT get
                // this code). A non-method ≥2-candidate set falls through to rule 3/4 over the first
                // candidate (data-model.md FR-003 rule 2).
                return Optional.of(overloadedMethodId(from, candidates));
            }
            resolved = candidates.get(0); // 1 candidate, or a ≥2 non-method set → resolve & fall to rule 3/4.
        }

        if (result.diagnostics().contains("trace.search_budget_exhausted")) {
            return Optional.of(new TraverseWhyNot(WhyNot.SEARCH_BUDGET_EXHAUSTED,
                    "The search budget was exhausted before a path was found.",
                    "Lower maxDepth or use a more specific link scope and retry."));
        }

        // Rule 3: class node, direction includes reverse, zero incoming edges of the active filter.
        TraverseDirection direction = query.direction() == null ? TraverseDirection.FORWARD : query.direction();
        boolean includesReverse =
                direction == TraverseDirection.REVERSE || direction == TraverseDirection.BOTH;
        if (includesReverse && isJavaClass(snapshot, resolved) && noIncomingOfFilter(snapshot, resolved, query)) {
            return Optional.of(classNodeNoIncoming(resolved));
        }

        // Rule 4: generic fallback.
        return Optional.of(noPathWithinBounds(resolved));
    }

    private static boolean isJavaClass(GraphSnapshot snapshot, String id) {
        return JAVA_CLASS_KIND.equals(snapshot.artifact(id).map(Artifact::kind).orElse(null));
    }

    /** FR-003 rule 2: every candidate node must be {@code java.method} kind (matched as DATA, FR-003a). */
    private static boolean allJavaMethod(GraphSnapshot snapshot, List<String> candidates) {
        for (String id : candidates) {
            if (!JAVA_METHOD_KIND.equals(snapshot.artifact(id).map(Artifact::kind).orElse(null))) {
                return false;
            }
        }
        return true;
    }

    /**
     * FR-003 rule-3 link-type-filter semantics: with a non-empty filter, count only incoming edges
     * whose type is in the filter; with an empty/absent filter, count ALL incoming edges (matching the
     * unfiltered traversal's own edge scope). Returns true when zero such incoming edges exist.
     */
    private static boolean noIncomingOfFilter(GraphSnapshot snapshot, String id,
                                              RetrievalService.TraverseQuery query) {
        // Clean the filter the SAME way the BFS traversal does (RetrievalService.traverseWithSnapshot
        // strips null/blank entries; empty-after-clean ⇒ all link types) so the "active link-type filter"
        // the classifier reasons about is exactly the one the engine searched (no malformed-filter skew).
        Set<String> filter = query.linkTypeFilter() == null ? Set.of()
                : query.linkTypeFilter().stream()
                        .filter(t -> t != null && !t.isBlank())
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        boolean filtered = !filter.isEmpty();
        for (Link link : snapshot.linksTo(id)) {
            if (!filtered || filter.contains(link.type())) {
                return false;
            }
        }
        return true;
    }

    // ---- template emitters (goldens own the exact strings) ----

    private static TraverseWhyNot missingEndpoint(String from) {
        return new TraverseWhyNot(TraverseWhyNot.MISSING_ENDPOINT,
                "from artifact '" + from + "' does not exist in the index.",
                "Fix the id or re-index; no candidate ids share this prefix in the current snapshot.");
    }

    private static TraverseWhyNot overloadedMethodId(String from, List<String> candidates) {
        return new TraverseWhyNot(TraverseWhyNot.OVERLOADED_METHOD_ID,
                "from id '" + from + "' is a method id without a parameter signature; "
                        + "node ids are signature-qualified.",
                "Retry with one of these candidate ids: " + String.join(", ", candidates));
    }

    private static TraverseWhyNot classNodeNoIncoming(String from) {
        return new TraverseWhyNot(TraverseWhyNot.CLASS_NODE_NO_INCOMING,
                "'" + from + "' is a java.class node; calls edges target its java.method nodes, "
                        + "so a reverse/both traverse from the class has no incoming call edges.",
                "Traverse from a java.method node on this class, or use impact() to find "
                        + "what depends on the class.");
    }

    private static TraverseWhyNot noPathWithinBounds(String from) {
        return new TraverseWhyNot(TraverseWhyNot.NO_PATH_WITHIN_BOUNDS,
                "No path was found from '" + from + "' within the searched depth/path bounds.",
                "Widen maxDepth, relax linkTypeFilter, or check the id.");
    }
}
