package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.api.model.review.Resolution;
import io.effective.retrieval.core.api.model.review.ResolvedTarget;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Feature 212 (RC1a, research D2): resolves caller-supplied {@link ReviewTarget}s to stable artifact
 * IDs, honestly (US3). It is fully deterministic and unit-testable against a stub
 * {@link ReviewTargetSearch}.
 *
 * <p>Resolution rules:
 * <ul>
 *   <li>{@code artifactId} → {@link GraphSnapshot#artifact(String)} present ⇒ {@link Resolution#EXACT},
 *       absent ⇒ {@link Resolution#UNRESOLVED}. (No search needed.)</li>
 *   <li>{@code name} → {@link ReviewTargetSearch#byName}, ranked exact-FQN above simple-name with a
 *       stable lexicographic tiebreak by artifact ID. A single exact-FQN hit ⇒ {@link Resolution#EXACT};
 *       a single simple-name-only hit ⇒ {@link Resolution#INFERRED}; two or more hits ⇒
 *       {@link Resolution#AMBIGUOUS} (candidate list capped at
 *       {@link ResolvedTarget#CANDIDATE_CAP}); zero hits ⇒ {@link Resolution#UNRESOLVED}. NEVER an
 *       auto-pick on a score tie.</li>
 *   <li>{@code path} → {@link ReviewTargetSearch#byPath}, ranked exact-path above normalized/suffix
 *       with a stable lexicographic tiebreak. Single exact ⇒ EXACT; single normalized ⇒ INFERRED;
 *       multiple ⇒ AMBIGUOUS; none ⇒ UNRESOLVED.</li>
 * </ul>
 */
public final class TargetResolver {

    /**
     * The candidate window requested from the search port. Large enough to report an exact total /
     * omitted count for ambiguous targets while staying bounded (no full-index scan).
     *
     * <p><strong>Documented ceiling (I2):</strong> this window also caps
     * {@link ResolvedTarget#candidatesTotal()}. When a name/path query matches MORE than
     * {@code SEARCH_WINDOW} artifacts, the search port returns at most this many rows, so
     * {@code candidatesTotal} reports the count <em>within the window</em> (i.e. {@code SEARCH_WINDOW}),
     * NOT the true index-wide match count. This is a deliberate bound, not a silent misreport — callers
     * should treat {@code candidatesTotal == SEARCH_WINDOW} on an ambiguous target as "at least this
     * many" and narrow the query.
     */
    static final int SEARCH_WINDOW = 100;

    /** Ranks exact (FQN / path) matches above inexact, then lexicographically by artifact ID. */
    private static final Comparator<RankedCandidate> RANK =
            Comparator.comparing((RankedCandidate rc) -> rc.exact ? 0 : 1)
                    .thenComparing(rc -> rc.candidate.artifactId());

    private final ReviewTargetSearch search;

    public TargetResolver(ReviewTargetSearch search) {
        this.search = Objects.requireNonNull(search, "search");
    }

    /** Resolve every target, preserving input order. */
    public List<ResolvedTarget> resolveAll(GraphSnapshot snapshot, List<ReviewTarget> targets) {
        Objects.requireNonNull(snapshot, "snapshot");
        List<ResolvedTarget> out = new ArrayList<>();
        for (ReviewTarget target : targets == null ? List.<ReviewTarget>of() : targets) {
            out.add(resolve(snapshot, target));
        }
        return List.copyOf(out);
    }

    /** Resolve a single target. */
    public ResolvedTarget resolve(GraphSnapshot snapshot, ReviewTarget target) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(target, "target");
        return switch (target.kind()) {
            case ARTIFACT_ID -> resolveById(snapshot, target);
            case NAME -> resolveBySearch(target, search.byName(target.ref(), SEARCH_WINDOW),
                    target.ref());
            case PATH -> resolveBySearch(target, search.byPath(target.ref(), SEARCH_WINDOW),
                    target.ref());
        };
    }

    private ResolvedTarget resolveById(GraphSnapshot snapshot, ReviewTarget target) {
        if (snapshot.exists(target.ref())) {
            return ResolvedTarget.resolved(target, target.ref(), Resolution.EXACT);
        }
        return ResolvedTarget.unresolved(target);
    }

    /**
     * Shared name/path resolution: classify each candidate as exact (matches {@code query} on its
     * disambiguator) vs inexact, rank deterministically, then decide the resolution.
     */
    private ResolvedTarget resolveBySearch(ReviewTarget target, List<Candidate> rawCandidates,
                                           String query) {
        List<Candidate> candidates = rawCandidates == null ? List.of() : rawCandidates;
        if (candidates.isEmpty()) {
            return ResolvedTarget.unresolved(target);
        }

        // Classify + de-duplicate by artifactId. De-dup is order-INDEPENDENT: if ANY row for an
        // artifactId is an exact (FQN/path) match, that artifactId is classified exact — so the
        // EXACT-vs-INFERRED verdict never depends on which duplicate row the port happened to return
        // first. The representative Candidate kept is the first non-blank occurrence (a LinkedHashMap
        // preserves that input order).
        java.util.Map<String, RankedCandidate> byId = new java.util.LinkedHashMap<>();
        for (Candidate c : candidates) {
            if (c == null || c.artifactId().isBlank()) {
                continue;
            }
            boolean exact = isExact(c, query, target);
            RankedCandidate existing = byId.get(c.artifactId());
            if (existing == null) {
                byId.put(c.artifactId(), new RankedCandidate(c, exact));
            } else if (exact && !existing.exact) {
                // Upgrade the classification to exact, keeping the first-seen representative candidate.
                byId.put(c.artifactId(), new RankedCandidate(existing.candidate, true));
            }
        }
        List<RankedCandidate> ranked = new ArrayList<>(byId.values());
        ranked.sort(RANK);

        int total = ranked.size();
        if (total == 1) {
            RankedCandidate only = ranked.get(0);
            Resolution resolution = only.exact ? Resolution.EXACT : Resolution.INFERRED;
            return ResolvedTarget.resolved(target, only.candidate.artifactId(), resolution);
        }

        // Two or more hits ⇒ ambiguous; never auto-pick. Cap the displayed candidate list.
        int cap = ResolvedTarget.CANDIDATE_CAP;
        List<Candidate> shown = new ArrayList<>();
        for (int i = 0; i < ranked.size() && i < cap; i++) {
            shown.add(ranked.get(i).candidate);
        }
        int omitted = Math.max(0, total - shown.size());
        return new ResolvedTarget(target, null, Resolution.AMBIGUOUS, shown, omitted, total);
    }

    /** A candidate is "exact" when its disambiguator matches the query verbatim. */
    private static boolean isExact(Candidate c, String query, ReviewTarget target) {
        String q = query == null ? "" : query.trim();
        return switch (target.kind()) {
            case NAME -> !c.qualifiedName().isBlank() && c.qualifiedName().equals(q);
            case PATH -> !c.sourcePath().isBlank() && c.sourcePath().equals(q);
            case ARTIFACT_ID -> c.artifactId().equals(q);
        };
    }

    /** Internal: a candidate plus its exact/inexact classification, for deterministic ranking. */
    private record RankedCandidate(Candidate candidate, boolean exact) {
    }
}
