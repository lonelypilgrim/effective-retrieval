package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import java.util.Set;

/**
 * Feature 345 (US4, FR-024/FR-025) — the ONE predicate both the test-coverage surface and the
 * index-state surface answer "is this generation indexed?" with.
 *
 * <p>Before this feature the two surfaces answered it independently: {@code RetrievalService.status()}
 * from the persisted manifest, and {@link TestCoverageReadModel} from
 * {@code snapshot.artifactCount() == 0L}. A generation holding zero artifacts was therefore reported
 * {@code INVALID} — a bound, readable generation — by one and {@code test_coverage.not_indexed} by the
 * other. Two predicates cannot be kept in agreement by review; one predicate cannot disagree with
 * itself, which is why this type exists rather than a second copy of the vocabulary.
 *
 * <h2>The closed vocabulary (FR-024)</h2>
 *
 * <ul>
 *   <li><b>indexed</b> — {@code FRESH}, {@code CURRENT}, {@code STALE}, {@code PARTIAL},
 *       {@code INVALID}. {@code INVALID} is the load-bearing member: it is precisely the state this
 *       feature introduces for the headline zero-artifact case, so a set omitting it would let the
 *       original contradiction survive under a new name.</li>
 *   <li><b>not indexed</b> — {@code NOT_INDEXED}, {@code INCOMPATIBLE}. No readable generation is
 *       bound, so neither surface has anything to describe.</li>
 *   <li><b>{@code FAILED} follows the binding</b>, not the token: indexed when a prior readable
 *       generation remains bound, not indexed otherwise. That is also the rule an aggregate this build
 *       does not recognise gets, and the rule the {@link #UNKNOWN} signal gets — see below.</li>
 * </ul>
 *
 * <h2>Why an unknown aggregate falls back to the binding</h2>
 *
 * <p>{@link #UNKNOWN} is what the callers with no manifest in scope supply — the two-argument
 * {@link TestCoverageReadModel#coverage(GraphSnapshot, String)} overload that {@code recommend_tests}
 * and {@code assemble_review_context} delegate through. Their answer is therefore decided by SNAPSHOT
 * CLASSIFICATION: a snapshot that loaded and carries a non-blank generation id IS a bound generation,
 * whatever its artifact count. That default is deliberate and is pinned by tests, because the
 * alternative — defaulting those callers to "not indexed" — would reproduce exactly the disagreement
 * FR-024 exists to remove, on the two surfaces that consume coverage most.
 *
 * <p>{@code diagnostics} is the FR-025 carrier: the coverage diagnostics the index-state surface would
 * publish for this generation, produced by {@code CoverageVerdictEvaluator} and copied onto the
 * coverage view rather than re-derived. It is deliberately NOT the feature-259 recall-signal list —
 * conflating the two would set an unrelated caveat instead of surfacing the coverage code.
 *
 * @param aggregate the index-state aggregate token, or {@code null} when the caller has no index state
 *                  in scope
 * @param diagnostics the coverage diagnostics the index-state surface carries for this generation
 * @since 345
 */
public record IndexStateSignal(String aggregate, List<Diagnostic> diagnostics) {

    /** FR-024's not-indexed half: no readable generation is bound, whatever is on disk. */
    private static final Set<String> NOT_INDEXED_AGGREGATES = Set.of("NOT_INDEXED", "INCOMPATIBLE");

    /** FR-024's indexed half. {@code FAILED} is absent on purpose — it follows the binding. */
    private static final Set<String> INDEXED_AGGREGATES =
            Set.of("FRESH", "CURRENT", "STALE", "PARTIAL", "INVALID");

    /** No index state in scope: the answer falls back to the binding rule. */
    public static final IndexStateSignal UNKNOWN = new IndexStateSignal(null, List.of());

    public IndexStateSignal {
        diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
    }

    /** The signal for an aggregate with no coverage diagnostics (the index-state surface's own read). */
    public static IndexStateSignal of(String aggregate) {
        return new IndexStateSignal(aggregate, List.of());
    }

    /**
     * FR-024's answer for {@code snapshot} under this signal — the single predicate both surfaces use.
     *
     * <p>Order matters: an explicit not-indexed aggregate wins over a snapshot that happens to be
     * readable on disk. A stale {@code graph-snapshot.json} left beside a manifest this build cannot
     * read is exactly the case where snapshot classification alone would answer "indexed" while the
     * index-state surface answers {@code INCOMPATIBLE}.
     */
    public boolean indexed(GraphSnapshot snapshot) {
        if (aggregate != null && NOT_INDEXED_AGGREGATES.contains(aggregate)) {
            return false;
        }
        if (!bound(snapshot)) {
            return false;
        }
        // An indexed aggregate over a bound snapshot; FAILED and any unrecognised token fall through to
        // the binding, which `bound` has already established.
        return true;
    }

    /** True when this aggregate is in FR-024's indexed half by token alone (no binding consulted). */
    public static boolean indexedAggregate(String aggregate) {
        return aggregate != null && INDEXED_AGGREGATES.contains(aggregate);
    }

    /** True when this aggregate is in FR-024's not-indexed half by token alone. */
    public static boolean notIndexedAggregate(String aggregate) {
        return aggregate != null && NOT_INDEXED_AGGREGATES.contains(aggregate);
    }

    /**
     * A readable generation is bound. The coverage service only ever hands this type a snapshot it
     * already loaded successfully, so "loaded and carries a generation id" is the whole test.
     */
    private static boolean bound(GraphSnapshot snapshot) {
        return snapshot != null
                && snapshot.graphGenerationId() != null
                && !snapshot.graphGenerationId().isBlank();
    }
}
