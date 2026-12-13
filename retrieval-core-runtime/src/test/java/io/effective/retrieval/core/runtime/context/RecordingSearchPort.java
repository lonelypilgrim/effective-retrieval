package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.RankedResult;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Feature 335 (T008) — a {@link RelatedContextAssembler.SearchPort} double that records what it was handed
 * and applies the kind inclusion set the way the real search does.
 *
 * <p><b>Why it applies the filter rather than just recording it.</b> A double that recorded the kinds but
 * returned every row would let a broken assembler look correct: the recorded set would be right while the
 * seeds came from an unnarrowed window. Applying the set makes the double a faithful stand-in for a search
 * that enforces the {@code FILTER} clause, so "which artifacts anchored the packet" is a real observation
 * and not a courtesy.
 *
 * <p><b>Arity is applied too</b>, by truncating to {@code maxResults}. That is what makes an out-of-window
 * fixture possible: rows beyond the requested arity are genuinely unreachable, so a test can distinguish a
 * search that was narrowed from a result that was filtered afterwards.
 */
final class RecordingSearchPort implements RelatedContextAssembler.SearchPort {

    /** The full candidate ranking, in order, as the underlying index would return it unnarrowed. */
    private final List<RankedResult> ranking;

    /** Kind of each candidate, by artifact id — the double's stand-in for the indexed `kind` field. */
    private final java.util.Map<String, String> kindById;

    private final List<String> queries = new ArrayList<>();
    private final List<Integer> arities = new ArrayList<>();
    private final List<Set<String>> kindSets = new ArrayList<>();

    RecordingSearchPort(List<RankedResult> ranking, java.util.Map<String, String> kindById) {
        this.ranking = List.copyOf(ranking);
        this.kindById = java.util.Map.copyOf(kindById);
    }

    /**
     * Feature 336: this double stands in for a search that applies the kind narrowing but on which the
     * shared suppression policy changed nothing — the FR-004 no-op class. Pre- and post-policy views are
     * therefore the same list, {@code droppedCount} is zero and no role demotion reordered anything, which
     * is what {@link RelatedContextAssembler.SeedSearchHits#passThrough(List)} means. Tests that need a
     * suppression-bearing result construct {@code SeedSearchHits} directly rather than teaching this
     * double to simulate a policy it does not own.
     */
    @Override
    public RelatedContextAssembler.SeedSearchHits search(String query, int maxResults,
            Set<String> allowedKinds) {
        queries.add(query);
        arities.add(maxResults);
        kindSets.add(allowedKinds == null ? Set.of() : new LinkedHashSet<>(allowedKinds));

        List<RankedResult> filtered = new ArrayList<>();
        for (RankedResult row : ranking) {
            if (allowedKinds != null && !allowedKinds.isEmpty()
                    && !allowedKinds.contains(kindById.get(row.artifactId()))) {
                continue;
            }
            filtered.add(row);
            if (filtered.size() >= maxResults) {
                break;
            }
        }
        return RelatedContextAssembler.SeedSearchHits.passThrough(filtered);
    }

    /** Exactly how many times the assembler searched — FR-010 allows one per assembly. */
    int invocationCount() {
        return queries.size();
    }

    /** The arity of the n-th call, for exact assertion (SC-003). */
    int arity(int call) {
        return arities.get(call);
    }

    /** The inclusion set of the n-th call, for exact assertion (RC-005 case 1a). */
    Set<String> allowedKinds(int call) {
        return kindSets.get(call);
    }

    String query(int call) {
        return queries.get(call);
    }
}
