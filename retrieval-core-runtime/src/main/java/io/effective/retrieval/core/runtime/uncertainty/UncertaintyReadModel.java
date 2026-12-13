package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Feature 167 — the ONE shared service that composes the {@code uncertainty} block for a RESOLVED subject on
 * the change-safety surfaces. A PURE projection over already-persisted facts: it mints NO artifacts/links,
 * re-runs NO extractor/resolver, calls NO model, and reads ONLY via the BOUNDED
 * {@code GraphSnapshot.artifact}/{@code linksFrom}/{@code linksTo} accessors — never
 * {@code linksUnboundedScan()}.
 *
 * <p>Deterministic: identical snapshot input yields an {@code equals} block regardless of artifact/link
 * insertion order (every list sorted by an explicit total order).
 *
 * <p><b>Plugin-first</b>: references ONLY registered namespaced kind/link/field STRINGS; imports NO
 * {@code io.effective.retrieval.plugin.*} package (enforced by {@code UncertaintyReadModelImportGuardTest}).
 */
public final class UncertaintyReadModel {

    static final String LINK_CALLS = "calls";
    static final String LINK_DECLARES = "declares";
    static final String KIND_JAVA_INTERFACE = "java.interface";
    static final String FIELD_RESOLUTION_STRATEGY = "resolutionStrategy";
    static final String FIELD_CANDIDATE_COUNT = "candidateCount";
    static final String STRATEGY_DECLARING_CLASS_FALLBACK = "declaring-class-fallback";
    // Feature 343 (FR-014): read as generic Map STRING values, exactly like the two keys above — no
    // plugin import (UncertaintyReadModelImportGuardTest forbids io.effective.retrieval.plugin.*).
    static final String FIELD_INVOCATION_FORM = "invocationForm";
    static final String FIELD_TARGET_RESOLUTION = "targetResolution";

    /** The {@code linkType} a null discovery link defaults to (GraphTraversalService.linkType(null)); I-2. */
    static final String IMPACT_UNKNOWN_LINK_TYPE = "unknown";

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Compose the FULL {@code uncertainty} block for {@code subject} over its {@code calls}-neighborhood
     * (callers via {@code linksTo}, callees via {@code linksFrom}). Bounded reads only.
     *
     * @param snapshot the active snapshot (bounded reads only)
     * @param subject  the resolved subject artifact
     * @return the composed block, or a {@code clean()} block when inputs are null
     */
    public UncertaintyBlock compose(GraphSnapshot snapshot, Artifact subject) {
        return compose(snapshot, subject, UncertaintyBlock.BLOCK_BYTE_BUDGET);
    }

    /**
     * I-3 (167 remediation) — compose the FULL block with a CALLER-supplied byte budget so the surface can
     * GUARANTEE co-residency: the block trims to {@code min(BLOCK_BYTE_BUDGET, byteHeadroom)} (uncertainty is
     * advisory / lowest-priority, so trimming it under envelope pressure is correct), re-marking {@code
     * truncated}. A non-positive {@code byteHeadroom} clamps to a tiny floor so the block degrades to
     * counts-only (empty lists) rather than blowing the envelope.
     *
     * @param byteHeadroom the surface's remaining bytes (ceiling − current envelope size); the effective block
     *                     budget is {@code min(BLOCK_BYTE_BUDGET, byteHeadroom)}
     */
    public UncertaintyBlock compose(GraphSnapshot snapshot, Artifact subject, int byteHeadroom) {
        if (snapshot == null || subject == null) {
            return UncertaintyBlock.cleanBlock();
        }
        int effectiveBudget = Math.min(UncertaintyBlock.BLOCK_BYTE_BUDGET, Math.max(0, byteHeadroom));
        Accumulator acc = new Accumulator();
        acc.accumulate(snapshot, subject.id());
        return finish(acc, effectiveBudget);
    }

    /**
     * Feature 266 (US1/FR-002c) — compose the merged {@code uncertainty} block for a {@code java.class}
     * subject as the UNION over its declared {@code java.method} {@code memberIds}. The accumulation reuses the
     * SAME per-member calls-neighborhood walk {@link #compose} runs for a single subject, accumulated across
     * members into one shared accumulator BEFORE any cap/byte-trim (gather-then-truncate). Each {@code calls}
     * edge belongs to exactly one member, so the merged counts are a true union (NOT an average of per-member
     * scalars; FR-002c). For a single-member class this is byte-identical to {@link #compose} on that member
     * (the N=1 equivalence oracle). {@code memberIds} arrive in the feature-207 ENTRY_ORDER; the block ordering
     * is re-derived from the merged population, so member-iteration order does not leak.
     */
    public UncertaintyBlock composeForMembers(GraphSnapshot snapshot, List<String> memberIds, int byteHeadroom) {
        if (snapshot == null || memberIds == null || memberIds.isEmpty()) {
            return UncertaintyBlock.cleanBlock();
        }
        int effectiveBudget = Math.min(UncertaintyBlock.BLOCK_BYTE_BUDGET, Math.max(0, byteHeadroom));
        Accumulator acc = new Accumulator();
        for (String memberId : memberIds) {
            acc.accumulate(snapshot, memberId);
        }
        return finish(acc, effectiveBudget);
    }

    /**
     * Mutable accumulation state for one or more subjects' calls-neighborhoods. The per-subject walk is
     * identical to the legacy single-subject path; {@link #composeForMembers} runs it once per member so a
     * class rolls up to the union of its members' uncertainty without averaging per-member scalars.
     */
    private static final class Accumulator {
        int inferred = 0;
        int heuristic = 0;
        final List<UncertaintyLink> heuristicLinks = new ArrayList<>();
        // C3: each declaring-class-fallback link appears at most once, keyed by (from,to) across ALL members.
        final Map<String, UnpinnedCall> unpinned = new LinkedHashMap<>();
        // I-1 structural interface dispatch: distinct callee members whose declaring type is an interface.
        final TreeSet<String> interfaceDispatchMembers = new TreeSet<>();

        void accumulate(GraphSnapshot snapshot, String subjectId) {
            // Callers (incoming calls): subjectId is the target.
            for (Link link : snapshot.linksTo(subjectId)) {
                if (!LINK_CALLS.equals(link.type())) {
                    continue;
                }
                Confidence band = link.confidence();
                if (band == Confidence.INFERRED) {
                    inferred++;
                }
                if (band == Confidence.HEURISTIC) {
                    heuristic++;
                    heuristicLinks.add(new UncertaintyLink(link.sourceId(), subjectId,
                            reason(stringField(link, FIELD_RESOLUTION_STRATEGY))));
                }
            }
            // Callees (outgoing calls): subjectId is the source.
            for (Link link : snapshot.linksFrom(subjectId)) {
                if (!LINK_CALLS.equals(link.type())) {
                    continue;
                }
                String calleeId = link.targetId();
                Confidence band = link.confidence();
                if (band == Confidence.INFERRED) {
                    inferred++;
                }
                if (band == Confidence.HEURISTIC) {
                    heuristic++;
                    heuristicLinks.add(new UncertaintyLink(subjectId, calleeId,
                            reason(stringField(link, FIELD_RESOLUTION_STRATEGY))));
                }
                String strategy = stringField(link, FIELD_RESOLUTION_STRATEGY);
                Integer candidateCount = intField(link, FIELD_CANDIDATE_COUNT);
                // Feature 343 (FR-004/FR-014): the PREDICATE is unchanged — still strategy ==
                // declaring-class-fallback AND candidateCount > 1. The two facet keys are PROJECTED onto
                // the row, never used to derive it: re-deriving unpinned from targetResolution == may
                // would newly admit count==0 fallbacks and fork this gate, which is the second-vocabulary
                // defect FR-004 exists to prevent. Unpinned stays a strict subset of `may`.
                if (STRATEGY_DECLARING_CLASS_FALLBACK.equals(strategy)
                        && candidateCount != null && candidateCount > 1) {
                    String key = subjectId + " " + calleeId;
                    unpinned.putIfAbsent(key, new UnpinnedCall(subjectId, calleeId,
                            "member unpinned among " + candidateCount + " declaring-class candidates",
                            candidateCount, stringField(link, FIELD_INVOCATION_FORM),
                            stringField(link, FIELD_TARGET_RESOLUTION)));
                }
                if (declaringTypeIsInterface(snapshot, calleeId)) {
                    interfaceDispatchMembers.add(calleeId);
                }
            }
        }
    }

    /** Sort + cap + byte-trim the accumulated population into the final block (shared single/merged path). */
    private UncertaintyBlock finish(Accumulator acc, int effectiveBudget) {
        int inferred = acc.inferred;
        int heuristic = acc.heuristic;
        TreeSet<String> interfaceDispatchMembers = acc.interfaceDispatchMembers;
        List<UncertaintyLink> heuristicLinks = new ArrayList<>(acc.heuristicLinks);
        heuristicLinks.sort(UncertaintyBlock.HEURISTIC_ORDER);
        List<UnpinnedCall> unpinnedCalls = new ArrayList<>(acc.unpinned.values());
        unpinnedCalls.sort(UncertaintyBlock.UNPINNED_ORDER);
        // I-1: capture the TRUE unpinned total BEFORE any cap/byte-trim so the legacy scalar never under-reports.
        int unpinnedTotal = unpinnedCalls.size();

        // Feature 230 (I1): compute the count-bearing byReason breakdown over the FULL uncertainty population
        // (every heuristic link reason + every unpinned-call reason), BEFORE any list cap/byte-trim.
        // Feature 230 (O2, post-impl): byReason itself is capped at MAX_BY_REASON. Because the reason vocabulary
        // is NOT bounded < 20 (the unpinned-call reason embeds the per-call candidateCount, and the heuristic
        // resolutionStrategy is plugin-extensible), >20 DISTINCT reasons CAN occur — so sum(capped byReason)
        // would UNDER-report the true population. We therefore also carry the TRUE reason-instance population
        // (heuristicLinks.size() + unpinnedCalls.size(), the exact set byReason tallies) and the omitted
        // distinct-reason count, so the collapsed count is honest and decoupled from the capped sum.
        int byReasonTotal = heuristicLinks.size() + unpinnedCalls.size();
        List<UncertaintyBlock.ReasonCount> byReason = byReason(heuristicLinks, unpinnedCalls);
        int byReasonOmittedCount = distinctReasonCount(heuristicLinks, unpinnedCalls) - byReason.size();

        return capped(heuristic, inferred, heuristicLinks, unpinnedCalls,
                interfaceDispatchMembers.size(), unpinnedTotal, effectiveBudget, byReason,
                byReasonTotal, byReasonOmittedCount);
    }

    /** Distinct reason strings over the FULL population — used to surface honest byReason cap overflow. */
    private static int distinctReasonCount(List<UncertaintyLink> heuristicLinks,
            List<UnpinnedCall> unpinnedCalls) {
        TreeSet<String> distinct = new TreeSet<>();
        for (UncertaintyLink link : heuristicLinks) {
            distinct.add(link.reason());
        }
        for (UnpinnedCall call : unpinnedCalls) {
            distinct.add(call.reason());
        }
        return distinct.size();
    }

    /**
     * Documented cap for the byReason breakdown (FR-017). NOT a bounded-vocabulary guarantee: the unpinned-call
     * reason embeds the per-call candidateCount and the heuristic resolutionStrategy is plugin-extensible, so
     * >20 DISTINCT reasons CAN occur. When they do, {@code byReasonOmittedCount} reports the overflow and the
     * collapsed count is sourced from {@code byReasonTotal} (the true population) rather than the capped sum.
     */
    static final int MAX_BY_REASON = UncertaintyBlock.MAX_BY_REASON_CAP;

    /**
     * Feature 230 (I1) — tally the FULL heuristic-uncertainty population by reason: every heuristic link's
     * reason + every unpinned call's reason, count-DESC then reason-ASC, top-20 honest overflow. The byReason
     * counts sum to the FULL population size (heuristicLinks.size() + unpinnedCalls.size()).
     */
    private static List<UncertaintyBlock.ReasonCount> byReason(List<UncertaintyLink> heuristicLinks,
            List<UnpinnedCall> unpinnedCalls) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (UncertaintyLink link : heuristicLinks) {
            counts.merge(link.reason(), 1, Integer::sum);
        }
        for (UnpinnedCall call : unpinnedCalls) {
            counts.merge(call.reason(), 1, Integer::sum);
        }
        List<UncertaintyBlock.ReasonCount> all = new ArrayList<>(counts.size());
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            all.add(new UncertaintyBlock.ReasonCount(e.getKey(), e.getValue()));
        }
        all.sort(java.util.Comparator.comparingInt(UncertaintyBlock.ReasonCount::count).reversed()
                .thenComparing(UncertaintyBlock.ReasonCount::reason));
        return all.size() > MAX_BY_REASON ? List.copyOf(all.subList(0, MAX_BY_REASON)) : List.copyOf(all);
    }

    /**
     * Compose the DOCUMENTED IMPACT SUBSET block from the hops the {@code impact} traversal already holds — NO
     * additional snapshot reads (SC-010). Counts span ALL traversed link types (I-1, all-link-type
     * reachability). A hop whose discovery link is null defaults to HEURISTIC structurally and is EXCLUDED from
     * {@code heuristicLinkCount} and does NOT flip {@code clean} (I-2). Full lists are empty;
     * {@code reasonSummary} is the sorted-distinct traversed linkType names.
     *
     * @param hops the impact hops (each carries only a {@code confidence} band + {@code linkType})
     * @return the subset block (empty lists, counts + reasonSummary only)
     */
    public UncertaintyBlock composeImpactSubset(List<ImpactHop> hops) {
        if (hops == null || hops.isEmpty()) {
            return UncertaintyBlock.cleanBlock();
        }
        int inferred = 0;
        int heuristic = 0;
        TreeSet<String> reasons = new TreeSet<>();
        for (ImpactHop hop : hops) {
            reasons.add(hop.linkType());
            Confidence band = hop.confidence();
            if (band == Confidence.INFERRED) {
                inferred++;
            }
            if (band == Confidence.HEURISTIC && !isNullDiscoveryLink(hop)) {
                heuristic++;
            }
        }
        List<String> reasonSummary = new ArrayList<>(reasons);
        boolean clean = heuristic == 0;
        String note = clean ? null : noteFor(heuristic, List.of(), 0, true);
        return new UncertaintyBlock(clean, heuristic, inferred, List.of(), List.of(), 0, reasonSummary,
                false, 0, null, note, 0);
    }

    /**
     * A null-discovery-link hop (I-2): {@code GraphTraversalService} sets {@code linkType="unknown"} and
     * {@code confidence=HEURISTIC} when the discovery link was null. A real HEURISTIC hop carries a real link
     * type, so this is the structural marker of a lookup MISS (not doubt).
     */
    private static boolean isNullDiscoveryLink(ImpactHop hop) {
        return hop.confidence() == Confidence.HEURISTIC && IMPACT_UNKNOWN_LINK_TYPE.equals(hop.linkType());
    }

    /** Apply per-list caps + the byte budget, set truncation, and derive the advisory note (full surfaces). */
    private static UncertaintyBlock capped(int heuristicCount, int inferredCount,
            List<UncertaintyLink> heuristicLinks, List<UnpinnedCall> unpinnedCalls, int interfaceDispatchCount,
            int unpinnedTotal, int byteBudget, List<UncertaintyBlock.ReasonCount> byReason,
            int byReasonTotal, int byReasonOmittedCount) {
        int hKept = Math.min(heuristicLinks.size(), UncertaintyBlock.MAX_HEURISTIC_LINKS);
        int uKept = Math.min(unpinnedCalls.size(), UncertaintyBlock.MAX_UNPINNED_CALLS);
        UncertaintyBlock block = build(heuristicCount, inferredCount,
                heuristicLinks.subList(0, hKept), unpinnedCalls.subList(0, uKept),
                interfaceDispatchCount, heuristicLinks.size() + unpinnedCalls.size(), unpinnedTotal, byReason,
                byReasonTotal, byReasonOmittedCount);
        // Defense-in-depth byte budget (I-3: the surface passes its remaining headroom so the block always
        // co-resides under the envelope ceiling): trim trailing entries (unpinned first, then heuristic) to fit.
        while (block.omittedCount() < heuristicLinks.size() + unpinnedCalls.size()
                && serializedSize(block) > byteBudget) {
            if (uKept > 0) {
                uKept--;
            } else if (hKept > 0) {
                hKept--;
            } else {
                break;
            }
            block = build(heuristicCount, inferredCount,
                    heuristicLinks.subList(0, hKept), unpinnedCalls.subList(0, uKept),
                    interfaceDispatchCount, heuristicLinks.size() + unpinnedCalls.size(), unpinnedTotal,
                    byReason, byReasonTotal, byReasonOmittedCount);
        }
        return block;
    }

    private static UncertaintyBlock build(int heuristicCount, int inferredCount,
            List<UncertaintyLink> heuristicLinks, List<UnpinnedCall> unpinnedCalls,
            int interfaceDispatchCount, int totalEntries, int unpinnedTotal,
            List<UncertaintyBlock.ReasonCount> byReason, int byReasonTotal, int byReasonOmittedCount) {
        int omitted = totalEntries - heuristicLinks.size() - unpinnedCalls.size();
        boolean truncated = omitted > 0;
        boolean clean = heuristicCount == 0 && unpinnedCalls.isEmpty() && interfaceDispatchCount == 0
                && !truncated;
        String followup = truncated
                ? UncertaintyBlock.FOLLOWUP_PREFIX + followupCursor(heuristicLinks, unpinnedCalls)
                : null;
        String note = clean ? null
                : noteFor(heuristicCount, unpinnedCalls, interfaceDispatchCount, false);
        return new UncertaintyBlock(clean, heuristicCount, inferredCount,
                List.copyOf(heuristicLinks), List.copyOf(unpinnedCalls), interfaceDispatchCount,
                List.of(), truncated, omitted, followup, note, unpinnedTotal, byReason,
                byReasonTotal, byReasonOmittedCount);
    }

    /** A deterministic resume cursor: the last kept entry's {@code from|to} (heuristic preferred, else unpinned). */
    private static String followupCursor(List<UncertaintyLink> heuristicLinks,
            List<UnpinnedCall> unpinnedCalls) {
        if (!heuristicLinks.isEmpty()) {
            UncertaintyLink last = heuristicLinks.get(heuristicLinks.size() - 1);
            return last.from() + "|" + last.to();
        }
        if (!unpinnedCalls.isEmpty()) {
            UnpinnedCall last = unpinnedCalls.get(unpinnedCalls.size() - 1);
            return last.from() + "|" + last.to();
        }
        return "start";
    }

    /** Deterministic advisory note derived from the present doubt categories; never per-run free text. */
    private static String noteFor(int heuristicCount, List<UnpinnedCall> unpinnedCalls,
            int interfaceDispatchCount, boolean impact) {
        if (impact) {
            return "heuristic impacted hops present — blast radius partly inferred";
        }
        if (heuristicCount > 0 || !unpinnedCalls.isEmpty()) {
            return "heuristic links present — consider validate_refactoring";
        }
        return "interface-dispatch ambiguity present — consider validate_refactoring";
    }

    private static int serializedSize(UncertaintyBlock block) {
        try {
            return JSON.writeValueAsBytes(block).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0;
        }
    }

    /** Reason string for a HEURISTIC link: {@code calls/<strategy>}. */
    private static String reason(String strategy) {
        return LINK_CALLS + "/" + (strategy == null || strategy.isBlank() ? "unknown" : strategy);
    }

    private static boolean declaringTypeIsInterface(GraphSnapshot snapshot, String memberId) {
        for (Link link : snapshot.linksTo(memberId)) {
            if (LINK_DECLARES.equals(link.type())) {
                Optional<Artifact> declaring = snapshot.artifact(link.sourceId());
                if (declaring.map(a -> KIND_JAVA_INTERFACE.equals(a.kind())).orElse(false)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String stringField(Link link, String key) {
        Object value = link.fields().get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        return String.valueOf(value).trim();
    }

    private static Integer intField(Link link, String key) {
        Object value = link.fields().get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
