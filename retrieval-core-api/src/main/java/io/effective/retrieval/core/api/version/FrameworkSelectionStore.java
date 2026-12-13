package io.effective.retrieval.core.api.version;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Feature 122: the per-run store of resolved framework-version decisions (FR-002/003/003a). The
 * substrate is framework-agnostic — it compares OPAQUE {@code versionBand} strings and receives the
 * conflict sentinel band + confidence as caller-supplied DATA, so core never names {@code jpa-*}.
 *
 * <p>Determinism comes from the commutative conflict-aware {@link #resolve} (a same-band write is
 * idempotent; a different-band write promotes the key to CONFLICT with the SORTED union of bands),
 * the sorted {@code candidateBands} invariant, and the sorted-key {@link #snapshot()} — NOT from
 * thread-safety: the coordinator writes the store single-threaded from {@code doIndex}.
 */
public interface FrameworkSelectionStore {

    /**
     * Conflict-aware write (FR-003a). First write installs the candidate; a later write with the SAME
     * band is idempotent; a later write with a DIFFERENT band promotes the key to
     * {@code conflictState=CONFLICT}, replaces the band with {@code conflictSentinelBand}, sets the
     * confidence to {@code conflictConfidence}, and records the SORTED union of all seen bands in
     * {@code candidateBands}. COMMUTATIVE — install order A-then-B equals B-then-A.
     *
     * @param decisionId the FR-002a id (key)
     * @param candidate the decision to install/merge
     * @param conflictSentinelBand the plugin-supplied band stamped on a promoted CONFLICT key
     * @param conflictConfidence the plugin-supplied confidence for a promoted CONFLICT key
     */
    WriteResult resolve(String decisionId, FrameworkSelection candidate, String conflictSentinelBand,
            Confidence conflictConfidence);

    Optional<FrameworkSelection> get(String decisionId);

    /**
     * FR-016 precedence query: the most-specific in-scope decision (file &gt; path &gt; sourceRoot &gt;
     * project) matching {@code pluginId}/{@code frameworkId}/{@code axis} among the candidate scopes.
     *
     * <p>KEPT in 122 as a 122B-only seam — NO 122 production path calls it; it is consumed only by the
     * DEFERRED US3 manual-override engine. A 122 unit test covers it against a manually-seeded store.
     */
    Optional<FrameworkSelection> mostSpecific(String pluginId, String frameworkId, String axis,
            List<VersionScope> candidateScopesMostSpecificFirst);

    /** FR-012: register a NEW path-scope conflict decision; idempotent by id (first write wins). */
    FrameworkSelection registerConflict(String decisionId, FrameworkSelection conflict);

    /** Deterministic sorted-key copy for manifest persistence (D9). */
    Map<String, FrameworkSelection> snapshot();

    /** Setter-injection default (D1/FR-003): an empty, in-memory store. */
    static FrameworkSelectionStore empty() {
        return new InMemoryFrameworkSelectionStore();
    }

    /**
     * Default in-memory store backed by a plain insertion-ordered {@link LinkedHashMap} (NOT a
     * {@code ConcurrentHashMap}: the coordinator writes single-threaded from {@code doIndex}).
     */
    final class InMemoryFrameworkSelectionStore implements FrameworkSelectionStore {
        private final Map<String, FrameworkSelection> decisions = new LinkedHashMap<>();

        @Override
        public WriteResult resolve(String decisionId, FrameworkSelection candidate,
                String conflictSentinelBand, Confidence conflictConfidence) {
            requireText(decisionId, "decisionId");
            if (candidate == null) {
                throw new IllegalArgumentException("candidate is required");
            }
            FrameworkSelection existing = decisions.get(decisionId);
            if (existing == null) {
                decisions.put(decisionId, candidate);
                return new WriteResult(WriteOutcome.INSTALLED, candidate);
            }
            if (existing.versionBand().equals(candidate.versionBand())) {
                return new WriteResult(WriteOutcome.IDEMPOTENT, existing);
            }
            // Already promoted to the sentinel and the candidate is one of the union members → idempotent.
            if (existing.conflictState() == ConflictState.CONFLICT
                    && existing.candidateBands().contains(candidate.versionBand())) {
                return new WriteResult(WriteOutcome.IDEMPOTENT, existing);
            }
            FrameworkSelection promoted = promote(existing, candidate, conflictSentinelBand, conflictConfidence);
            decisions.put(decisionId, promoted);
            return new WriteResult(WriteOutcome.AMBIGUOUS, promoted);
        }

        private FrameworkSelection promote(FrameworkSelection existing, FrameworkSelection candidate,
                String conflictSentinelBand, Confidence conflictConfidence) {
            requireText(conflictSentinelBand, "conflictSentinelBand");
            if (conflictConfidence == null) {
                throw new IllegalArgumentException("conflictConfidence is required");
            }
            // Sorted union of every seen band (the FrameworkSelection constructor re-sorts as well).
            java.util.TreeSet<String> union = new java.util.TreeSet<>();
            if (existing.conflictState() == ConflictState.CONFLICT) {
                union.addAll(existing.candidateBands());
            } else {
                union.add(existing.versionBand());
            }
            union.add(candidate.versionBand());
            // Merge evidence from both sides, bounded by the record cap.
            List<VersionEvidence> mergedEvidence = new ArrayList<>(existing.evidenceRefs());
            mergedEvidence.addAll(candidate.evidenceRefs());
            return new FrameworkSelection(existing.frameworkDecisionId(), existing.pluginId(),
                    existing.frameworkId(), existing.axis(), existing.scope(), conflictSentinelBand,
                    existing.dialectId(), SupportLevel.UNKNOWN, conflictConfidence, ConflictState.CONFLICT,
                    new ArrayList<>(union), mergedEvidence);
        }

        @Override
        public Optional<FrameworkSelection> get(String decisionId) {
            return Optional.ofNullable(decisions.get(decisionId));
        }

        @Override
        public Optional<FrameworkSelection> mostSpecific(String pluginId, String frameworkId, String axis,
                List<VersionScope> candidateScopesMostSpecificFirst) {
            if (candidateScopesMostSpecificFirst == null) {
                return Optional.empty();
            }
            List<VersionScope> ordered = new ArrayList<>(candidateScopesMostSpecificFirst);
            ordered.sort((a, b) -> Integer.compare(b.precedence(), a.precedence()));
            for (VersionScope scope : ordered) {
                String id = FrameworkDecisionId.of(pluginId, frameworkId, axis, scope.type(), scope.scopeKey());
                FrameworkSelection found = decisions.get(id);
                if (found != null) {
                    return Optional.of(found);
                }
            }
            return Optional.empty();
        }

        @Override
        public FrameworkSelection registerConflict(String decisionId, FrameworkSelection conflict) {
            requireText(decisionId, "decisionId");
            if (conflict == null) {
                throw new IllegalArgumentException("conflict is required");
            }
            FrameworkSelection existing = decisions.putIfAbsent(decisionId, conflict);
            return existing == null ? conflict : existing;
        }

        @Override
        public Map<String, FrameworkSelection> snapshot() {
            // Sorted-key, insertion-ordered, unmodifiable copy: deterministic for manifest persistence (D9).
            return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(new TreeMap<>(decisions)));
        }

        private static String requireText(String value, String label) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(label + " is required");
            }
            return value;
        }
    }
}
