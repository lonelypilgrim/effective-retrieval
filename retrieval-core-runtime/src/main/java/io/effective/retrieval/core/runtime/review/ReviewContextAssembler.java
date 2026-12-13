package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ArchitectureSection;
import io.effective.retrieval.core.api.model.review.CalleeRef;
import io.effective.retrieval.core.api.model.review.CoverageRef;
import io.effective.retrieval.core.api.model.review.CoverageSection;
import io.effective.retrieval.core.api.model.review.ImpactRef;
import io.effective.retrieval.core.api.model.review.ImpactSection;
import io.effective.retrieval.core.api.model.review.MemberRef;
import io.effective.retrieval.core.api.model.review.Neighbor;
import io.effective.retrieval.core.api.model.review.NeighborList;
import io.effective.retrieval.core.api.model.review.NeighborhoodSection;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.SmellsSection;
import io.effective.retrieval.core.api.model.review.SpineRef;
import io.effective.retrieval.core.api.model.review.StructureRef;
import io.effective.retrieval.core.api.model.review.TargetReview;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Feature 212 (RC1a, T020): the role-conditioned, deterministic, bounded section assembler for a
 * {@code code-reviewer} review packet. Re-implements the {@code calls} neighborhood projection over
 * {@code snapshot.linksFrom/linksTo} (the fix-context {@code neighbors} helper is {@code private static},
 * research C2), reuses {@link GraphTraversalService#findImpacted} for reverse-impact (enriching each hop's
 * evidence via a {@code snapshot.artifact(id)} lookup, since {@code ImpactHop} carries no file:line), and
 * {@link TestCoverageReadModel} for the coverage section. Every collection is sorted before capping so the
 * output is byte-reproducible (no HashMap/HashSet order).
 */
public final class ReviewContextAssembler {

    /** The {@code code-reviewer} default include set (research D3 / FR-019). */
    public static final List<String> CODE_REVIEWER_INCLUDES =
            List.of("structure", "neighborhood", "impact", "coverage", "smells");

    /** The {@code test-reviewer} default include set (feature 213 / RC1b FR-003). */
    public static final List<String> TEST_REVIEWER_INCLUDES =
            List.of("structure", "coverage", "smells");

    /** The {@code architecture-reviewer} default include set (feature 214 RC2a + 215 RC2b claimChecks). */
    public static final List<String> ARCHITECTURE_REVIEWER_INCLUDES =
            List.of("architecture", "structure", "smells", "claimChecks");

    static final String CALLS = "calls";

    static final String DECLARES = "declares";

    /**
     * Feature 339 (FR-006) — the link types a review packet's assembly actually walks. Named here rather
     * than re-typed at the emit site so the completeness block's posture is folded over the same
     * vocabulary the walk uses; two independently-maintained lists would drift and the block would end up
     * describing a walk that never happened.
     */
    static final java.util.Set<String> WALKED_LINK_TYPES = java.util.Set.of(CALLS, DECLARES);

    private final ArtifactStructureService structureService;
    private final TestCoverageReadModel coverageReadModel;
    private final GraphTraversalService traversalService;
    private final ReviewSmellDetector smellDetector = new ReviewSmellDetector();

    public ReviewContextAssembler(ArtifactStructureService structureService,
                                  TestCoverageReadModel coverageReadModel,
                                  GraphTraversalService traversalService) {
        this.structureService = Objects.requireNonNull(structureService, "structureService");
        this.coverageReadModel = Objects.requireNonNull(coverageReadModel, "coverageReadModel");
        this.traversalService = Objects.requireNonNull(traversalService, "traversalService");
    }

    /**
     * Build one {@link TargetReview} for {@code artifactId}, selecting sections from {@code includes} and
     * honoring {@code controls} (cap + minConfidence). {@code truncationSink} accumulates whether any section
     * omitted content (drives {@code meta.truncated}/{@code meta.cursor}).
     */
    public TargetReview assemble(GraphSnapshot snapshot, String artifactId, List<String> includes,
                                 ReviewControls controls, TruncationSink truncationSink) {
        return assemble(snapshot, artifactId, includes, controls, truncationSink, false);
    }

    /**
     * Build one {@link TargetReview}. {@code uncoveredCallees==true} (the {@code test-reviewer} role, feature
     * 213) additionally populates {@code coverage.uncoveredCallees}; for {@code code-reviewer} it stays empty
     * (RC1a behavior). All other section selection is identical and driven by {@code includes}.
     */
    public TargetReview assemble(GraphSnapshot snapshot, String artifactId, List<String> includes,
                                 ReviewControls controls, TruncationSink truncationSink,
                                 boolean uncoveredCallees) {
        return assemble(snapshot, artifactId, includes, controls, truncationSink, uncoveredCallees, null);
    }

    /**
     * Build one {@link TargetReview}; {@code archIndex != null} (the {@code architecture-reviewer} role,
     * feature 214) populates the {@code architecture} facts section. The index is built ONCE per call by the
     * service and shared across targets.
     */
    public TargetReview assemble(GraphSnapshot snapshot, String artifactId, List<String> includes,
                                 ReviewControls controls, TruncationSink truncationSink,
                                 boolean uncoveredCallees, ArchitectureFactsIndex archIndex) {
        Optional<Artifact> subject = snapshot.artifact(artifactId);
        StructureRef structure = includes.contains("structure")
                ? structure(snapshot, artifactId, subject.orElse(null), controls) : null;
        NeighborhoodSection neighborhood = includes.contains("neighborhood")
                ? neighborhood(snapshot, artifactId, controls, truncationSink) : null;
        ImpactSection impact = includes.contains("impact")
                ? impact(snapshot, artifactId, controls, truncationSink) : null;
        CoverageSection coverage = includes.contains("coverage")
                ? coverage(snapshot, artifactId, controls, truncationSink, uncoveredCallees) : null;
        SmellsSection smells = includes.contains("smells")
                ? smells(snapshot, artifactId, subject.orElse(null), archIndex) : null;
        ArchitectureSection architecture = (includes.contains("architecture") && archIndex != null)
                ? architecture(snapshot, artifactId, subject.orElse(null), archIndex, truncationSink) : null;
        return new TargetReview(artifactId, structure, neighborhood, impact, coverage, smells, architecture);
    }

    // ===== smells (feature 225) =====

    /**
     * Feature 225: the {@code smells} section for a target. When the architecture facts index is available
     * (built by the service for smells-including roles — critique C1), the deterministic
     * {@link ReviewSmellDetector} runs over it and the section is {@code (findings, detectorAvailable=true)} —
     * even when {@code findings} is empty ("ran, found nothing", D3). When the index is {@code null} (facts
     * genuinely unavailable) the prior {@link SmellsSection#unavailable()} contract is preserved and the
     * service emits {@code smells.detector_unavailable} (AC8). The cycle is keyed on {@code subject.module()}
     * EXACTLY as the architecture section is (D7; {@code module()} normalizes blank → {@code "root"}).
     */
    private SmellsSection smells(GraphSnapshot snapshot, String artifactId, Artifact subject,
                                 ArchitectureFactsIndex archIndex) {
        if (archIndex == null) {
            return SmellsSection.unavailable();
        }
        String module = subject == null ? "" : subject.module();
        return new SmellsSection(smellDetector.detect(snapshot, archIndex, artifactId, module), true);
    }

    // ===== architecture (RC2a) =====

    private ArchitectureSection architecture(GraphSnapshot snapshot, String artifactId, Artifact subject,
                                             ArchitectureFactsIndex archIndex, TruncationSink sink) {
        String module = subject == null ? "" : subject.module();
        ArchitectureSection.InstabilityFact instability = archIndex.instability(module);
        ArchitectureFactsIndex.CycleResult cycle = archIndex.cycle(module);
        if (cycle.truncated()) {
            sink.markTruncated();
        }
        ArchitectureSection.HubFact hub = archIndex.hub(snapshot, artifactId);
        String role = "";
        if (subject != null && subject.fields() != null) {
            Object roleField = subject.fields().get("architecturalRole");
            role = roleField == null ? "" : String.valueOf(roleField);
        }
        return new ArchitectureSection(module, instability, cycle.cyclic(), cycle.path(), cycle.truncated(),
                hub, role);
    }

    // ===== structure =====

    private StructureRef structure(GraphSnapshot snapshot, String artifactId, Artifact subject,
                                   ReviewControls controls) {
        // Reuse describe(...) for the bounded identity projection (FR-007 / research reuse map).
        List<Diagnostic> freshnessDiags = new ArrayList<>();
        structureService.describe(snapshot, StructureRequest.of(artifactId), freshnessDiags);
        String kind = subject == null ? "" : subject.kind();
        String qualifiedName = subject == null ? "" : subject.qualifiedName();
        String sourcePath = subject == null ? "" : stripLineSuffix(subject.sourceLocation());
        Integer sourceLine = subject == null ? null : startLine(subject);

        // Members: the declares-edge children, sorted by artifactId, bounded by the per-section cap.
        List<MemberRef> all = new ArrayList<>();
        for (Link link : snapshot.linksFrom(artifactId)) {
            if (!DECLARES.equals(link.type())) {
                continue;
            }
            Optional<Artifact> member = snapshot.artifact(link.targetId());
            if (member.isEmpty()) {
                continue;
            }
            Artifact m = member.get();
            all.add(new MemberRef(m.id(), m.name(), m.kind(), startLine(m)));
        }
        all.sort(Comparator.comparing(MemberRef::artifactId));
        int cap = controls.perSectionCap();
        boolean truncated = all.size() > cap;
        int omitted = Math.max(0, all.size() - cap);
        List<MemberRef> members = truncated ? all.subList(0, cap) : all;
        return new StructureRef(artifactId, kind, qualifiedName, sourcePath, sourceLine,
                List.copyOf(members), truncated, omitted);
    }

    // ===== neighborhood =====

    private NeighborhoodSection neighborhood(GraphSnapshot snapshot, String artifactId,
                                             ReviewControls controls, TruncationSink sink) {
        NeighborList callees = projectNeighbors(snapshot, artifactId, true, controls, "callees", sink);
        NeighborList callers = projectNeighbors(snapshot, artifactId, false, controls, "callers", sink);
        // Spine (framework entrypoints) is empty in RC1a — no entrypoint edges projected here.
        return new NeighborhoodSection(callers, callees, List.of());
    }

    /**
     * Project the {@code calls} neighbors of {@code artifactId}. {@code outgoing==true} yields callees
     * ({@code linksFrom}, the call target); {@code outgoing==false} yields callers ({@code linksTo}, the call
     * source). Confidence-labelled, minConfidence-filtered, sorted by (rank, artifactId), capped.
     *
     * <p>Package-visible so RC1b (feature 213) can reuse the callee enumeration for {@code uncoveredCallees}.
     */
    NeighborList projectNeighbors(GraphSnapshot snapshot, String artifactId, boolean outgoing,
                                  ReviewControls controls, String section, TruncationSink sink) {
        List<RankedNeighbor> ranked = enumerateNeighbors(snapshot, artifactId, outgoing, controls);
        int cap = controls.perSectionCap();
        boolean truncated = ranked.size() > cap;
        int omitted = Math.max(0, ranked.size() - cap);
        List<Neighbor> shown = new ArrayList<>();
        for (int i = 0; i < ranked.size() && i < cap; i++) {
            shown.add(ranked.get(i).neighbor);
        }
        String handle = "";
        if (truncated) {
            sink.markTruncated();
            String lastId = shown.isEmpty() ? "" : shown.get(shown.size() - 1).artifactId();
            handle = section + "@after=" + lastId;
        }
        return new NeighborList(List.copyOf(shown), truncated, omitted, handle);
    }

    /**
     * Enumerate the {@code calls} neighbors of {@code artifactId} (RC1b reuses this for callee coverage).
     * De-duplicated by neighbor artifactId (highest-confidence edge wins), minConfidence-filtered, sorted by
     * (confidence-rank, artifactId). NOT capped — callers cap.
     */
    List<RankedNeighbor> enumerateNeighbors(GraphSnapshot snapshot, String artifactId, boolean outgoing,
                                            ReviewControls controls) {
        Iterable<Link> edges = outgoing ? snapshot.linksFrom(artifactId) : snapshot.linksTo(artifactId);
        Map<String, Neighbor> byId = new LinkedHashMap<>();
        for (Link link : edges) {
            if (!CALLS.equals(link.type())) {
                continue;
            }
            String neighborId = outgoing ? link.targetId() : link.sourceId();
            Confidence confidence = link.confidence() == null ? Confidence.HEURISTIC : link.confidence();
            if (belowThreshold(confidence, controls.minConfidence())) {
                continue;
            }
            Optional<Artifact> art = snapshot.artifact(neighborId);
            String kind = art.map(Artifact::kind).orElse("");
            String name = art.map(Artifact::name).orElse(neighborId);
            List<Evidence> evidence = relationshipEvidence(link, art.orElse(null));
            Neighbor candidate = new Neighbor(neighborId, kind, name, confidence, evidence);
            Neighbor existing = byId.get(neighborId);
            if (existing == null
                    || ReviewPacketWire.confidenceRank(confidence)
                            < ReviewPacketWire.confidenceRank(existing.confidence())) {
                byId.put(neighborId, candidate);
            }
        }
        List<RankedNeighbor> ranked = new ArrayList<>();
        for (Neighbor n : byId.values()) {
            ranked.add(new RankedNeighbor(n));
        }
        ranked.sort(Comparator
                .comparingInt((RankedNeighbor r) -> ReviewPacketWire.confidenceRank(r.neighbor.confidence()))
                .thenComparing(r -> r.neighbor.artifactId()));
        return ranked;
    }

    // ===== reverse-impact =====

    private ImpactSection impact(GraphSnapshot snapshot, String artifactId, ReviewControls controls,
                                 TruncationSink sink) {
        ImpactTraversalResult result =
                traversalService.findImpacted(snapshot, artifactId, controls.neighborhoodHops());
        Map<String, ImpactRef> byId = new LinkedHashMap<>();
        for (ImpactHop hop : result.hops()) {
            if (hop.artifactId() == null || hop.artifactId().isBlank()
                    || hop.artifactId().equals(artifactId)) {
                continue;
            }
            if (byId.containsKey(hop.artifactId())) {
                continue;
            }
            List<Evidence> evidence = impactEvidence(snapshot, hop);
            byId.put(hop.artifactId(),
                    new ImpactRef(hop.artifactId(), hop.artifactKind(), hop.hopDistance(), evidence));
        }
        List<ImpactRef> all = new ArrayList<>(byId.values());
        all.sort(Comparator.comparingInt(ImpactRef::hops).thenComparing(ImpactRef::artifactId));
        int cap = controls.perSectionCap();
        boolean truncated = all.size() > cap;
        int omitted = Math.max(0, all.size() - cap);
        List<ImpactRef> shown = truncated ? all.subList(0, cap) : all;
        String handle = "";
        if (truncated) {
            sink.markTruncated();
            String lastId = shown.isEmpty() ? "" : shown.get(shown.size() - 1).artifactId();
            handle = "impact@after=" + lastId;
        }
        return new ImpactSection(List.copyOf(shown), truncated, omitted, handle);
    }

    // ===== coverage =====

    private CoverageSection coverage(GraphSnapshot snapshot, String artifactId, ReviewControls controls,
                                     TruncationSink sink, boolean withUncoveredCallees) {
        TestCoverageView view = coverageReadModel.coverage(snapshot, artifactId);
        List<CoverageRef> all = new ArrayList<>();
        for (TestCoverageView.CoverageEntry entry : view.entries()) {
            Confidence confidence = parseConfidence(entry.confidence());
            List<Evidence> evidence = coverageEvidence(snapshot, entry);
            all.add(new CoverageRef(entry.targetId(), entry.targetKind(), evidenceKind(entry), confidence,
                    evidence));
        }
        // Feature 334 (FR-010): rank the EVIDENCE KIND first, mirroring the read model's own ENTRY_ORDER.
        // Without this leading key the sort below discarded the distinction the read model had already
        // established: naming-only entries are always HEURISTIC and call-evidence entries may be, so at
        // equal confidence a name match could precede — and, under the per-section cap, survive instead
        // of — a test that actually calls the code.
        all.sort(Comparator
                .comparingInt((CoverageRef r) -> r.callEvidence() ? 0 : 1)
                .thenComparingInt(r -> ReviewPacketWire.confidenceRank(r.confidence()))
                .thenComparing(CoverageRef::artifactId));
        int cap = controls.perSectionCap();
        boolean coveringTrunc = all.size() > cap;
        int coveringOmitted = Math.max(0, all.size() - cap);
        List<CoverageRef> shown = coveringTrunc ? all.subList(0, cap) : all;

        // uncoveredCallees (RC1b/feature 213): the target's outgoing `calls` callees with NO call-evidence
        // covering test. Enumerate via the shared helper (already deterministically ordered), bound the
        // EXAMINED callees by the per-section cap BEFORE the per-callee coverage fan-out, then keep those
        // whose coverage has zero call-evidence tests (naming-only counts as uncovered — FR-007).
        List<CalleeRef> uncovered = List.of();
        boolean calleeTrunc = false;
        int calleeOmitted = 0;
        String lastExaminedCalleeId = "";
        if (withUncoveredCallees) {
            List<RankedNeighbor> callees = enumerateNeighbors(snapshot, artifactId, true, controls);
            calleeTrunc = callees.size() > cap;
            calleeOmitted = Math.max(0, callees.size() - cap);
            List<RankedNeighbor> examined = calleeTrunc ? callees.subList(0, cap) : callees;
            if (!examined.isEmpty()) {
                lastExaminedCalleeId = examined.get(examined.size() - 1).neighbor().artifactId();
            }
            List<CalleeRef> kept = new ArrayList<>();
            for (RankedNeighbor rn : examined) {
                String calleeId = rn.neighbor().artifactId();
                TestCoverageView cv = coverageReadModel.coverage(snapshot, calleeId);
                boolean hasCallEvidence = cv.notes() != null && cv.notes().callEvidenceCount() > 0;
                if (!hasCallEvidence) {
                    kept.add(new CalleeRef(calleeId, rn.neighbor().kind(),
                            artifactEvidence(snapshot.artifact(calleeId).orElse(null))));
                }
            }
            uncovered = List.copyOf(kept);
        }

        boolean truncated = coveringTrunc || calleeTrunc;
        int omitted = coveringOmitted + calleeOmitted;
        String handle = "";
        if (truncated) {
            sink.markTruncated();
            // The resume marker points at the actual truncation boundary: the last shown covering test when
            // covering tests truncated, otherwise the last EXAMINED callee (not the last kept-uncovered one,
            // since the callee bound is over the examined set). Falls back to the subject only if nothing
            // examined. (Per RC1a D5, resumption is via re-request with a higher cap / get_test_coverage;
            // the handle is an honest "after this" marker, not an opaque replay token.)
            String lastId = coveringTrunc
                    ? (shown.isEmpty() ? "" : shown.get(shown.size() - 1).artifactId())
                    : (lastExaminedCalleeId.isEmpty() ? artifactId : lastExaminedCalleeId);
            handle = "get_test_coverage@after=" + lastId;
        }
        // Feature 334 (FR-012): the split comes from the coverage VIEW, the same source coverageGap reads —
        // never from the retained list. A section trimmed to empty must still report the artifact's true
        // coverage, or it would claim "no coverage of any kind" while coverageGap said otherwise.
        int callEvidenceCount = view.notes() == null ? 0 : view.notes().callEvidenceCount();
        int namingOnlyCount = view.notes() == null ? 0 : view.notes().namingOnlyCount();
        boolean coverageGap = view.notes() != null && callEvidenceCount == 0;
        return new CoverageSection(view.status(), TestCoverageView.DIRECTION_COVERED_BY,
                List.copyOf(shown), uncovered, callEvidenceCount, namingOnlyCount, coverageGap, truncated,
                omitted, handle);
    }

    /** Feature 334: map a coverage entry's evidence label onto the packet's evidence-kind vocabulary. */
    private static String evidenceKind(TestCoverageView.CoverageEntry entry) {
        return TestCoverageView.EVIDENCE_CALL.equals(entry.evidence())
                ? CoverageRef.CALL_EVIDENCE : CoverageRef.NAMING_ONLY;
    }

    // ===== global total-item budget (FR-013) =====

    /**
     * Enforce {@code maxContextItems} as a TOTAL item budget across the whole deterministic zone, on top
     * of the per-section caps already applied during assembly. FR-013 requires the packet to be bounded by
     * {@code maxContextItems} AND the per-section caps; without this step a single target could emit up to
     * (sections × perSectionCap) items while {@code meta.bounds.maxContextItems} advertised a smaller
     * budget — a false bound.
     *
     * <p>Counted items are: {@code structure.members}, {@code neighborhood.callers/callees/spine},
     * {@code impact.reverseImpact}, {@code coverage.coveringTests}, and {@code coverage.uncoveredCallees}
     * (empty in RC1a). The {@code smells} section's findings are deliberately NOT counted against this budget
     * (feature 225): they are already bounded (at most one finding per threshold-free kind per target) and are
     * high-signal evidence anchors, so they are kept whole rather than trimmed by total-item pressure.
     *
     * <p><strong>Deterministic keep-priority (code-reviewer; highest value kept longest):</strong>
     * <ol>
     *   <li>{@code coverage.coveringTests}</li>
     *   <li>{@code neighborhood.callees}</li>
     *   <li>{@code neighborhood.callers}</li>
     *   <li>{@code impact.reverseImpact}</li>
     *   <li>{@code structure.members}</li>
     *   <li>{@code neighborhood.spine}</li>
     * </ol>
     * Budget is allocated by walking sections in this priority order; within one priority tier sections
     * are visited in target (input) order. Each section keeps {@code min(remainingBudget, itemCount)}
     * items in their existing deterministic order (NO reordering); the remainder is dropped lowest-priority
     * first. A section trimmed by this step gets {@code truncated=true}, its {@code omittedCount} increased
     * by the dropped count, and its {@code followupHandle} set (reusing the per-section handle format).
     * Whenever ANY item is dropped here, {@code sink.markTruncated()} fires (driving
     * {@code meta.truncated}/{@code meta.cursor}). Fully deterministic — no hash-order reliance.
     */
    List<TargetReview> enforceTotalBudget(List<TargetReview> reviews, int budget, TruncationSink sink) {
        int total = 0;
        for (TargetReview r : reviews) {
            total += itemCount(r);
        }
        if (total <= budget) {
            return reviews;
        }
        // keep[targetIndex][sectionSlot] = number of items to KEEP in that section.
        int n = reviews.size();
        int[][] keep = new int[n][SLOT_COUNT];
        for (int i = 0; i < n; i++) {
            TargetReview r = reviews.get(i);
            for (int s = 0; s < SLOT_COUNT; s++) {
                keep[i][s] = slotSize(r, s);
            }
        }
        int remaining = budget;
        // Allocate budget in keep-priority order (KEEP_PRIORITY[0] is highest value), target order within.
        for (int slot : KEEP_PRIORITY) {
            for (int i = 0; i < n; i++) {
                int want = slotSize(reviews.get(i), slot);
                int grant = Math.min(want, Math.max(0, remaining));
                keep[i][slot] = grant;
                remaining -= grant;
            }
        }
        List<TargetReview> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(applyKeep(reviews.get(i), keep[i], sink));
        }
        return out;
    }

    private static int itemCount(TargetReview r) {
        int c = 0;
        for (int s = 0; s < SLOT_COUNT; s++) {
            c += slotSize(r, s);
        }
        return c;
    }

    // Slot indices for the per-section item lists.
    private static final int SLOT_CYCLE_PATH = 0;
    private static final int SLOT_COVERING_TESTS = 1;
    private static final int SLOT_UNCOVERED_CALLEES = 2;
    private static final int SLOT_CALLEES = 3;
    private static final int SLOT_CALLERS = 4;
    private static final int SLOT_REVERSE_IMPACT = 5;
    private static final int SLOT_MEMBERS = 6;
    private static final int SLOT_SPINE = 7;
    /** Feature 334: naming-only covering tests, ranked apart from the call-evidence ones. */
    private static final int SLOT_COVERING_TESTS_NAMING = 8;
    private static final int SLOT_COUNT = 9;

    /**
     * Slots in keep-priority order: highest value first (dropped last). {@code architecture.cyclePath} ranks
     * FIRST (feature 214): it is bounded cycle EVIDENCE whose whole point is honesty, so it must never be
     * trimmed before larger lists. {@code uncoveredCallees} sits directly after {@code coveringTests} (the
     * test-reviewer's two most valuable lists), so covering tests are retained over uncovered callees under
     * budget pressure (feature 213).
     *
     * <p><b>Feature 334.</b> {@code SLOT_COVERING_TESTS} now holds the CALL-EVIDENCE covering tests only, and
     * naming-only covering tests take their own slot below {@code impact.reverseImpact}. The rank-2
     * placement encodes "covering tests are the reviewer's most valuable list, so drop them last" — true of
     * a test that reaches the code, false of a name match. A name match is a lead, not evidence about the
     * change, so it must not outrank the change's own structural facts (callers, callees, reverse impact);
     * it is still a target-specific runnable test name, so it outranks generic structure and path listings.
     *
     * <p>Because {@code coveringTests} is ordered call-evidence-first (FR-010), the two slots are prefixes
     * of ONE list: the budget walk fills this slot before the naming one, so a non-zero naming keep implies
     * every call-evidence entry was kept, and the retained set is always a prefix — no reordering is
     * introduced by the split.
     */
    private static final int[] KEEP_PRIORITY = {
        SLOT_CYCLE_PATH, SLOT_COVERING_TESTS, SLOT_UNCOVERED_CALLEES, SLOT_CALLEES, SLOT_CALLERS,
        SLOT_REVERSE_IMPACT, SLOT_COVERING_TESTS_NAMING, SLOT_MEMBERS, SLOT_SPINE
    };

    /** Feature 334: how many of a section's covering tests are call-evidence (the rest are naming-only). */
    private static int callEvidenceCoveringTests(CoverageSection s) {
        int n = 0;
        for (CoverageRef r : s.coveringTests()) {
            if (r.callEvidence()) {
                n++;
            }
        }
        return n;
    }

    private static int slotSize(TargetReview r, int slot) {
        return switch (slot) {
            case SLOT_CYCLE_PATH -> r.architecture() == null ? 0 : r.architecture().cyclePath().size();
            case SLOT_COVERING_TESTS -> r.coverage() == null ? 0 : callEvidenceCoveringTests(r.coverage());
            case SLOT_COVERING_TESTS_NAMING -> r.coverage() == null ? 0
                    : r.coverage().coveringTests().size() - callEvidenceCoveringTests(r.coverage());
            case SLOT_UNCOVERED_CALLEES -> r.coverage() == null ? 0 : r.coverage().uncoveredCallees().size();
            case SLOT_CALLEES -> r.neighborhood() == null ? 0 : r.neighborhood().callees().neighbors().size();
            case SLOT_CALLERS -> r.neighborhood() == null ? 0 : r.neighborhood().callers().neighbors().size();
            case SLOT_REVERSE_IMPACT -> r.impact() == null ? 0 : r.impact().reverseImpact().size();
            case SLOT_MEMBERS -> r.structure() == null ? 0 : r.structure().members().size();
            case SLOT_SPINE -> r.neighborhood() == null ? 0 : r.neighborhood().spine().size();
            default -> 0;
        };
    }

    /** Rebuild a target review keeping only {@code keep[slot]} items per section (dropped tail trimmed). */
    private static TargetReview applyKeep(TargetReview r, int[] keep, TruncationSink sink) {
        StructureRef structure = trimStructure(r.structure(), keep[SLOT_MEMBERS], sink);
        NeighborhoodSection neighborhood = r.neighborhood() == null ? null : new NeighborhoodSection(
                trimNeighbors(r.neighborhood().callers(), keep[SLOT_CALLERS], "callers", sink),
                trimNeighbors(r.neighborhood().callees(), keep[SLOT_CALLEES], "callees", sink),
                trimSpine(r.neighborhood().spine(), keep[SLOT_SPINE], sink));
        ImpactSection impact = trimImpact(r.impact(), keep[SLOT_REVERSE_IMPACT], sink);
        CoverageSection coverage = trimCoverage(r.coverage(),
                keep[SLOT_COVERING_TESTS] + keep[SLOT_COVERING_TESTS_NAMING],
                keep[SLOT_UNCOVERED_CALLEES], sink);
        ArchitectureSection architecture = trimArchitecture(r.architecture(), keep[SLOT_CYCLE_PATH], sink);
        return new TargetReview(r.artifactId(), structure, neighborhood, impact, coverage, r.smells(),
                architecture);
    }

    private static StructureRef trimStructure(StructureRef s, int keep, TruncationSink sink) {
        if (s == null || s.members().size() <= keep) {
            return s;
        }
        int dropped = s.members().size() - keep;
        sink.markTruncated();
        // StructureRef carries no followupHandle field; truncated+omittedCount remain honest.
        return new StructureRef(s.artifactId(), s.kind(), s.qualifiedName(), s.sourcePath(), s.sourceLine(),
                List.copyOf(s.members().subList(0, keep)), true, s.omittedCount() + dropped);
    }

    private static NeighborList trimNeighbors(NeighborList list, int keep, String section,
                                              TruncationSink sink) {
        if (list == null || list.neighbors().size() <= keep) {
            return list;
        }
        int dropped = list.neighbors().size() - keep;
        sink.markTruncated();
        List<Neighbor> kept = List.copyOf(list.neighbors().subList(0, keep));
        String lastId = kept.isEmpty() ? "" : kept.get(kept.size() - 1).artifactId();
        return new NeighborList(kept, true, list.omittedCount() + dropped, section + "@after=" + lastId);
    }

    private static List<SpineRef> trimSpine(List<SpineRef> spine, int keep, TruncationSink sink) {
        if (spine == null || spine.size() <= keep) {
            return spine;
        }
        sink.markTruncated();
        return List.copyOf(spine.subList(0, keep));
    }

    private static ImpactSection trimImpact(ImpactSection s, int keep, TruncationSink sink) {
        if (s == null || s.reverseImpact().size() <= keep) {
            return s;
        }
        int dropped = s.reverseImpact().size() - keep;
        sink.markTruncated();
        List<ImpactRef> kept = List.copyOf(s.reverseImpact().subList(0, keep));
        String lastId = kept.isEmpty() ? "" : kept.get(kept.size() - 1).artifactId();
        return new ImpactSection(kept, true, s.omittedCount() + dropped, "impact@after=" + lastId);
    }

    private static CoverageSection trimCoverage(CoverageSection s, int keepCovering, int keepUncovered,
                                                TruncationSink sink) {
        if (s == null) {
            return null;
        }
        boolean coveringOver = s.coveringTests().size() > keepCovering;
        boolean uncoveredOver = s.uncoveredCallees().size() > keepUncovered;
        if (!coveringOver && !uncoveredOver) {
            return s;
        }
        sink.markTruncated();
        int dropped = 0;
        List<CoverageRef> keptCovering = s.coveringTests();
        if (coveringOver) {
            dropped += s.coveringTests().size() - keepCovering;
            keptCovering = List.copyOf(s.coveringTests().subList(0, keepCovering));
        }
        List<CalleeRef> keptUncovered = s.uncoveredCallees();
        if (uncoveredOver) {
            dropped += s.uncoveredCallees().size() - keepUncovered;
            keptUncovered = List.copyOf(s.uncoveredCallees().subList(0, keepUncovered));
        }
        // Single section handle: prefer the last surviving covering test, else the last uncovered callee.
        String lastId = !keptCovering.isEmpty() ? keptCovering.get(keptCovering.size() - 1).artifactId()
                : (!keptUncovered.isEmpty() ? keptUncovered.get(keptUncovered.size() - 1).artifactId() : "");
        // 334 (FR-012): the counts are carried through UNTOUCHED — they describe the artifact's coverage,
        // not this packet's retained list, exactly like coverageGap beside them.
        return new CoverageSection(s.status(), s.direction(), keptCovering, keptUncovered,
                s.callEvidenceCount(), s.namingOnlyCount(), s.coverageGap(),
                true, s.omittedCount() + dropped, "get_test_coverage@after=" + lastId);
    }

    private static ArchitectureSection trimArchitecture(ArchitectureSection s, int keep, TruncationSink sink) {
        if (s == null || s.cyclePath().size() <= keep) {
            return s;
        }
        // cyclePath ranks first in KEEP_PRIORITY, so this only fires under an extreme total budget; trimming
        // partial cycle evidence is honest (cyclePathTruncated=true), never silent.
        sink.markTruncated();
        return new ArchitectureSection(s.module(), s.instability(), s.cyclic(),
                List.copyOf(s.cyclePath().subList(0, keep)), true, s.hub(), s.role());
    }

    // ===== shared helpers =====

    private static boolean belowThreshold(Confidence value, Confidence threshold) {
        return ReviewPacketWire.confidenceRank(value) > ReviewPacketWire.confidenceRank(threshold);
    }

    private static List<Evidence> relationshipEvidence(Link link, Artifact neighbor) {
        if (link.evidence() != null && !link.evidence().isEmpty()) {
            return link.evidence();
        }
        return artifactEvidence(neighbor);
    }

    private static List<Evidence> impactEvidence(GraphSnapshot snapshot, ImpactHop hop) {
        Optional<Artifact> art = snapshot.artifact(hop.artifactId());
        if (art.isPresent()) {
            List<Evidence> ev = artifactEvidence(art.get());
            if (!ev.isEmpty()) {
                return ev;
            }
        }
        // Fall back to the hop's own source location (still honest file:line, no fabrication).
        String path = stripLineSuffix(hop.sourceLocation());
        if (path.isBlank()) {
            return List.of();
        }
        // Feature 338: two regimes through one construction. SourceLocations.startLine yields a real
        // line only when the hop's location string carries a ":L<n>" suffix. Branch on that
        // provenance and declare a literal member in each arm — never a ternary on the line value,
        // which would be indistinguishable from the derivation FR-003 forbids.
        Integer hopLine = parseStartLine(hop.sourceLocation());
        Confidence hopConfidence = hop.confidence() == null ? Confidence.HEURISTIC : hop.confidence();
        if (hopLine != null) {
            return List.of(new Evidence("review", path, hopLine, null, null,
                    "impact-hop", hopConfidence, EvidencePrecision.PARTIAL_LINE));
        }
        return List.of(new Evidence("review", path, null, null, null,
                "impact-hop", hopConfidence, EvidencePrecision.FILE_LEVEL));
    }

    private static List<Evidence> coverageEvidence(GraphSnapshot snapshot, TestCoverageView.CoverageEntry e) {
        return artifactEvidence(snapshot.artifact(e.targetId()).orElse(null));
    }

    private static List<Evidence> artifactEvidence(Artifact artifact) {
        if (artifact == null || artifact.evidence() == null || artifact.evidence().isEmpty()) {
            if (artifact == null) {
                return List.of();
            }
            String path = stripLineSuffix(artifact.sourceLocation());
            if (path.isBlank()) {
                return List.of();
            }
            // Feature 338: same two regimes. This branch is only reached when the artifact has NO
            // evidence, so startLine() always falls through to parsing the source-location string;
            // a ":L<n>" suffix gives a real nearest line, its absence gives a path and nothing more.
            Integer parsedLine = startLine(artifact);
            if (parsedLine != null) {
                return List.of(new Evidence(artifact.producer(), path, parsedLine, null, null,
                        "artifact-location", Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE));
            }
            return List.of(new Evidence(artifact.producer(), path, null, null, null,
                    "artifact-location", Confidence.INFERRED, EvidencePrecision.FILE_LEVEL));
        }
        return artifact.evidence();
    }

    private static Confidence parseConfidence(String token) {
        if (token == null) {
            return Confidence.HEURISTIC;
        }
        try {
            return Confidence.valueOf(token.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Confidence.HEURISTIC;
        }
    }

    private static Integer startLine(Artifact artifact) {
        if (artifact.evidence() != null) {
            for (Evidence e : artifact.evidence()) {
                if (e.lineStart() != null) {
                    return e.lineStart();
                }
            }
        }
        return parseStartLine(artifact.sourceLocation());
    }

    static String stripLineSuffix(String sourceLocation) {
        return SourceLocations.sourcePath(sourceLocation);
    }

    static Integer parseStartLine(String sourceLocation) {
        return SourceLocations.startLine(sourceLocation);
    }

    /** A neighbor plus its deterministic rank slot. */
    record RankedNeighbor(Neighbor neighbor) {
    }

    /** A mutable sink the per-section builders flip when content is omitted (drives meta.truncated/cursor). */
    public static final class TruncationSink {
        private boolean truncated;

        public void markTruncated() {
            this.truncated = true;
        }

        public boolean truncated() {
            return truncated;
        }
    }
}
