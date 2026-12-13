package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.rules.DoNotChangeSignatureRule;
import io.effective.retrieval.core.runtime.negative.rules.DoNotEditGeneratedRule;
import io.effective.retrieval.core.runtime.negative.rules.DoNotEditTableRule;
import io.effective.retrieval.core.runtime.negative.rules.DoNotMoveClassRule;
import io.effective.retrieval.core.runtime.negative.rules.DoNotRenameRule;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 166 — the ONE shared service that composes the {@code negativeConstraints} block for a RESOLVED
 * subject on BOTH read surfaces ({@code describe_artifact_structure} / {@code assemble_fix_context}). A PURE
 * projection over already-persisted facts: it mints NO artifacts/links, re-runs NO extractor/resolver, calls
 * NO model, and reads ONLY via the BOUNDED {@code GraphSnapshot.artifact}/{@code linksFrom}/{@code linksTo}
 * accessors — never {@code linksUnboundedScan()} (FR-004/SC-009).
 *
 * <p>Deterministic: identical snapshot input yields an {@code equals} block regardless of artifact/link
 * insertion order (every list sorted by an explicit total order, R4/FR-012).
 *
 * <p><b>Plugin-first</b>: references ONLY registered namespaced kind/link STRINGS; imports NO
 * {@code io.effective.retrieval.plugin.*} package (enforced by {@code NegativeConstraintsReadModelImportGuardTest}
 * for package imports; the per-rule firing fixtures guard against string drift, I2).
 */
public final class NegativeConstraintsReadModel {

    /** Hard cap on emitted constraints (FR-013); a merged multi-binding constraint counts ONCE (R7/I4). */
    public static final int MAX_CONSTRAINTS = 50;

    /** Hard cap on evidence rows per constraint (FR-013). */
    public static final int MAX_EVIDENCE = 10;

    /**
     * Defense-in-depth serialized-block byte budget (R6/I3/SC-006). The 50/10 COUNT caps bound the common
     * case; this budget guards the pathological worst case (50 long-reason constraints × 10 long-id evidence
     * rows can exceed 80 KiB). It is set BELOW the SMALLER {@code describe_artifact_structure} 64 KiB ceiling
     * (leaving headroom for the rest of the describe envelope), so the embedded block is safe on BOTH
     * surfaces (the 256 KiB FixContext ceiling is then trivially satisfied). Trimming drops trailing
     * (lowest-priority) constraints deterministically and re-marks truncation.
     */
    public static final int BLOCK_BYTE_BUDGET = 49152;

    static final String FOLLOWUP_PREFIX = "negativeConstraints@after=";

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private final List<NegativeConstraintRule> rules;

    public NegativeConstraintsReadModel() {
        this(List.of(
                new DoNotRenameRule(),
                new DoNotMoveClassRule(),
                new DoNotChangeSignatureRule(),
                new DoNotEditTableRule(),
                new DoNotEditGeneratedRule()));
    }

    /** Test seam: inject the rule set (e.g. a single rule for an isolated firing test). */
    public NegativeConstraintsReadModel(List<NegativeConstraintRule> rules) {
        this.rules = List.copyOf(rules);
    }

    /**
     * Compose the block for {@code subject}. {@code diagnostics} collects optional reduced-precision messages
     * (FR-005a) the caller may fold onto the host envelope. {@code configWarnings} is the CLOSED
     * config-diagnostic list collected by {@link NegativeConstraintsConfig#fromProfile} (deterministically
     * sorted + de-duplicated here).
     *
     * @param snapshot       the active snapshot (bounded reads only)
     * @param subject        the resolved subject artifact (non-null)
     * @param config         the loaded profile config
     * @param configWarnings the collected CLOSED config-diagnostic codes (may be null/empty)
     * @param diagnostics    a sink for reduced-precision diagnostics (may be null to discard)
     */
    public NegativeConstraintsBlock compose(GraphSnapshot snapshot, Artifact subject,
                                            NegativeConstraintsConfig config, List<String> configWarnings,
                                            List<String> diagnostics) {
        List<String> warnings = NegativeConstraintsConfig.sortedDistinct(configWarnings);
        if (snapshot == null || subject == null) {
            return NegativeConstraintsBlock.clean(warnings);
        }
        NegativeConstraintsConfig effective = config == null ? NegativeConstraintsConfig.DEFAULT : config;
        List<String> diagSink = diagnostics == null ? new ArrayList<>() : diagnostics;

        List<NegativeConstraint> constraints = new ArrayList<>();
        for (NegativeConstraintRule rule : rules) {
            if (effective.isDisabled(rule.code()) || !rule.appliesTo(subject)) {
                continue;
            }
            for (RawConstraint raw : rule.evaluate(snapshot, subject, effective, diagSink)) {
                constraints.add(finalize(raw, effective));
            }
        }

        constraints.sort(NegativeConstraintsBlock.ORDER);

        int total = constraints.size();
        int kept = Math.min(total, MAX_CONSTRAINTS);
        // Defense-in-depth (R6/I3): trim trailing constraints until the serialized block fits the byte budget.
        while (kept > 0 && serializedSize(block(constraints.subList(0, kept), total, warnings))
                > BLOCK_BYTE_BUDGET) {
            kept--;
        }
        return block(constraints.subList(0, kept), total, warnings);
    }

    /** Build a block from the first {@code kept} (already-ordered) constraints out of {@code total}. */
    private static NegativeConstraintsBlock block(List<NegativeConstraint> ordered, int total,
                                                  List<String> warnings) {
        List<NegativeConstraint> capped = new ArrayList<>(ordered);
        int omitted = total - capped.size();
        boolean truncated = omitted > 0;
        String followup = truncated ? FOLLOWUP_PREFIX + lastCode(capped) : null;
        boolean clean = capped.isEmpty() && !truncated;
        return new NegativeConstraintsBlock(clean, capped, truncated, omitted, followup, warnings);
    }

    private static int serializedSize(NegativeConstraintsBlock block) {
        try {
            return JSON.writeValueAsBytes(block).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0; // unserializable → treat as within budget (the surface layer surfaces the failure).
        }
    }

    /**
     * Fold a {@link RawConstraint} into a final {@link NegativeConstraint}: derive the weakest-link confidence
     * band across all supporting facts (FR-003), downgrade DO_NOT→ADVISORY when the band is not certain OR the
     * profile downgraded this rule (FR-015), sort evidence (R4), and cap evidence at {@link #MAX_EVIDENCE}
     * (R7/I4).
     */
    private static NegativeConstraint finalize(RawConstraint raw, NegativeConstraintsConfig config) {
        Confidence band = weakestBand(raw.facts());
        Severity severity = raw.baseSeverity();
        if (severity == Severity.DO_NOT
                && (!NegativeConstraint.isCertain(band) || config.isDowngraded(raw.code()))) {
            severity = Severity.ADVISORY;
        }

        List<ConstraintEvidence> sorted = new ArrayList<>(raw.facts().size());
        for (RawConstraint.Fact fact : raw.facts()) {
            sorted.add(fact.evidence());
        }
        sorted.sort(ConstraintEvidence.ORDER);

        boolean evidenceTruncated = sorted.size() > MAX_EVIDENCE;
        int evidenceOmitted = evidenceTruncated ? sorted.size() - MAX_EVIDENCE : 0;
        List<ConstraintEvidence> cappedEvidence = evidenceTruncated
                ? new ArrayList<>(sorted.subList(0, MAX_EVIDENCE))
                : sorted;

        return new NegativeConstraint(raw.code(), severity, raw.reason(), band,
                cappedEvidence, evidenceTruncated, evidenceOmitted);
    }

    /**
     * The weakest (least certain) confidence band across the supporting facts; EXACT when none. Reflects the
     * ACTUAL band of the weakest fact — a single MANUAL fact yields MANUAL (NOT EXACT), so the synthetic
     * MANUAL=certain path is observable (R10). EXACT and MANUAL are equally certain (weight 2): on a weight TIE
     * the band with the LOWER {@link #bandOrdinal} wins DETERMINISTICALLY (EXACT over MANUAL), so an EXACT+MANUAL
     * constraint is insertion-order-independent (I-1, FR-012/SC-004) — NOT the first-seen fact's band.
     */
    private static Confidence weakestBand(List<RawConstraint.Fact> facts) {
        if (facts.isEmpty()) {
            return Confidence.EXACT;
        }
        Confidence weakest = facts.get(0).confidence();
        for (RawConstraint.Fact fact : facts) {
            Confidence candidate = fact.confidence();
            int byWeight = Integer.compare(weight(candidate), weight(weakest));
            // Lower weight = weaker = chosen; on a weight tie, the lower bandOrdinal wins (EXACT before MANUAL).
            if (byWeight < 0 || (byWeight == 0 && bandOrdinal(candidate) < bandOrdinal(weakest))) {
                weakest = candidate;
            }
        }
        return weakest;
    }

    /** Certainty weight: EXACT/MANUAL == 2 (certain); INFERRED == 1; HEURISTIC == 0 (weakest). */
    private static int weight(Confidence confidence) {
        return switch (confidence) {
            case EXACT, MANUAL -> 2;
            case INFERRED -> 1;
            case HEURISTIC -> 0;
        };
    }

    /**
     * Deterministic total order used ONLY to break a weight tie (I-1): EXACT &lt; MANUAL &lt; INFERRED &lt;
     * HEURISTIC. Independent of the {@link Confidence} enum declaration order so the tie-break is explicit.
     */
    private static int bandOrdinal(Confidence confidence) {
        return switch (confidence) {
            case EXACT -> 0;
            case MANUAL -> 1;
            case INFERRED -> 2;
            case HEURISTIC -> 3;
        };
    }

    private static String lastCode(List<NegativeConstraint> constraints) {
        if (constraints.isEmpty()) {
            return "start"; // pathological: every constraint trimmed by the byte budget.
        }
        NegativeConstraint last = constraints.get(constraints.size() - 1);
        ConstraintEvidence primary = last.primaryEvidence();
        return last.code() + "|" + (primary == null ? "" : primary.id());
    }
}
