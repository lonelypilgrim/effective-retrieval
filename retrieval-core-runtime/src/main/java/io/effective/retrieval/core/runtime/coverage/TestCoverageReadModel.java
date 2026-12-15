package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.Notes;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 113 — the PURE test→production coverage aggregator. Computes a bounded {@link TestCoverageView} for
 * ONE subject id from the active {@link GraphSnapshot} by CONSUMING the persisted {@code calls} / {@code tests}
 * edges (NOT by re-running call resolution).
 *
 * <p><b>No I/O, no state.</b> Deterministic: identical snapshot input produces an {@code equals}
 * {@link TestCoverageView} regardless of artifact/link insertion order (entries sorted by evidence rank, then
 * confidence rank, then target id).
 *
 * <p><b>Bounded read path (FR-013):</b> reads via {@link GraphSnapshot#linksFrom(String)} /
 * {@link GraphSnapshot#linksTo(String)} / {@link GraphSnapshot#artifact(String)} ONLY.
 * {@link GraphSnapshot#linksUnboundedScan()} is NEVER called (audited by a throwing double).
 *
 * <p><b>Decoupled from the resolver (FR-014):</b> references ONLY registered namespaced kind/link STRINGS;
 * imports NO {@code io.effective.retrieval.plugin.*} package and NO resolver type. The single-implementor
 * interface→impl redirect (feature 064) is already baked into the persisted {@code calls} edge target, so
 * feature 089 raising {@code calls} recall improves coverage with no change here.
 */
public final class TestCoverageReadModel {

    /** Per-subject entry cap (constitution VI). */
    public static final int MAX_COVERAGE_ENTRIES = 100;

    /** Hard serialized-response ceiling. Mirrors {@code ArchitectureReadModel.RESPONSE_SIZE_CEILING}. */
    public static final int RESPONSE_SIZE_CEILING = 262144;

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    // ===== Registered namespaced STRINGS (plugin-first; no plugin import) =====
    static final String KIND_TEST_METHOD = "test.junit.method";
    static final String KIND_JAVA_METHOD = "java.method";
    static final String KIND_JAVA_CLASS = "java.class";
    static final String KIND_JAVA_INTERFACE = "java.interface";
    static final String LINK_CALLS = "calls";
    static final String LINK_TESTS = "tests";
    static final String LINK_DECLARES = "declares";
    // Feature 118: the test.junit.method → its java.method sibling edge (call evidence lives on the
    // sibling). Traversed (bounded) to surface the test's real production-call coverage.
    static final String LINK_SAME_METHOD_AS = "same_method_as";

    private final boolean recallSignalPresent;
    private final boolean sliceAfterDiagnostics;

    public TestCoverageReadModel() {
        this(false, false);
    }

    private TestCoverageReadModel(boolean recallSignalPresent, boolean sliceAfterDiagnostics) {
        this.recallSignalPresent = recallSignalPresent;
        this.sliceAfterDiagnostics = sliceAfterDiagnostics;
    }

    /**
     * Compose the bounded coverage view for {@code subjectId}. Never throws on degenerate inputs (null/empty
     * snapshot, null/blank/unknown subject) — returns the {@link TestCoverageView#STATUS_NOT_INDEXED} envelope.
     *
     * <p>Back-compat overload: no persisted recall signal, so the recall caveat NEVER fires (FR-016
     * false-alarm guard holds for callers that do not supply the signal).
     */
    public TestCoverageView coverage(GraphSnapshot snapshot, String subjectId) {
        return coverage(snapshot, subjectId, List.of());
    }

    /**
     * Feature 259 lane (caveat) — compose coverage AND, when a persisted recall-incompleteness signal is
     * present, append the {@code test_coverage.recall_lower_bound} caveat per the truth table
     * (contracts/read-model-caveat.md). {@code persistedRecallSignals} is the framework-agnostic carrier
     * (FR-018): the subset of persisted {@link Diagnostic}s whose code matches the GENERIC
     * {@link TestCoverageDiagnosticCodes#isRecallIncompleteSignal} convention — the read model NEVER
     * inspects a framework name (Principle I).
     */
    public TestCoverageView coverage(GraphSnapshot snapshot, String subjectId,
                                     List<Diagnostic> persistedRecallSignals) {
        return coverage(snapshot, subjectId, persistedRecallSignals, IndexStateSignal.UNKNOWN);
    }

    /**
     * Feature 345 (US4, FR-024/FR-025) — compose coverage against a KNOWN index state.
     *
     * <p>{@code indexState} answers "is this generation indexed?" with the same predicate the
     * index-state surface uses ({@link IndexStateSignal}), and carries the coverage diagnostics that
     * surface publishes so this one can repeat them rather than returning a bare not-indexed envelope.
     * Callers with no index state in scope pass {@link IndexStateSignal#UNKNOWN} (or use the
     * two/three-argument overloads), whose answer falls back to snapshot classification.
     */
    public TestCoverageView coverage(GraphSnapshot snapshot, String subjectId,
                                     List<Diagnostic> persistedRecallSignals, IndexStateSignal indexState) {
        return new TestCoverageReadModel(hasRecallSignal(persistedRecallSignals), false)
                .read(snapshot, subjectId, indexState);
    }

    TestCoverageView page(GraphSnapshot snapshot, String subjectId, List<Diagnostic> signals,
                          IndexStateSignal state, String root, CoveragePageRequest request) {
        if (request.invalid()) return CoveragePager.invalid();
        var full = new TestCoverageReadModel(hasRecallSignal(signals), true).read(snapshot, subjectId, state);
        return CoveragePager.select(full, snapshot, root, request);
    }

    private TestCoverageView read(GraphSnapshot snapshot, String subjectId, IndexStateSignal indexState) {
        IndexStateSignal state = indexState == null ? IndexStateSignal.UNKNOWN : indexState;
        // Feature 345 (T069, FR-024). This predicate used to read `snapshot.artifactCount() == 0L`, which
        // answered `not_indexed` for a generation that is bound, readable and honestly labelled INVALID
        // by the index-state surface — two components describing one generation two different ways.
        // Boundness is now decided by ONE shared predicate (IndexStateSignal), not by an artifact count.
        if (subjectId == null || subjectId.isBlank() || !state.indexed(snapshot)) {
            return notIndexed(subjectId);
        }
        Optional<Artifact> subject = snapshot.artifact(subjectId);
        if (subject.isEmpty()) {
            // A BOUND generation holding zero artifacts cannot resolve ANY subject, so the honest answer
            // is a bound-but-empty envelope carrying the index-state surface's own explanation (FR-025) —
            // not `not_indexed`, which asserts something false about the project. A NON-empty generation
            // with an unknown subject is unchanged: that subject really is absent.
            return snapshot.artifactCount() == 0L
                    ? boundEmpty(subjectId, generationId(snapshot), state)
                    : notIndexed(subjectId);
        }
        String kind = subject.get().kind();
        String generationId = generationId(snapshot);
        TestCoverageView view = switch (kind) {
            case KIND_TEST_METHOD -> coversFromTest(snapshot, subjectId, kind, generationId);
            case KIND_JAVA_METHOD -> coveredByForMethod(snapshot, subjectId, kind, generationId);
            case KIND_JAVA_CLASS -> coveredByForClass(snapshot, subjectId, kind, generationId);
            default -> empty(subjectId, kind, TestCoverageView.DIRECTION_COVERS, generationId);
        };
        return withIndexStateDiagnostics(view, state);
    }

    /**
     * FR-025 — append the index-state surface's coverage diagnostics to a BOUND view. Copied verbatim
     * (message, details, generation id and all) so the two surfaces cannot describe the same generation
     * in two different sentences; never routed through {@code persistedRecallSignals}, which is a
     * boolean latch for feature 259's caveat and would set an unrelated warning instead.
     */
    private static TestCoverageView withIndexStateDiagnostics(TestCoverageView view,
                                                              IndexStateSignal state) {
        if (view == null || state.diagnostics().isEmpty()) {
            return view;
        }
        List<Diagnostic> merged = new ArrayList<>(view.diagnostics());
        merged.addAll(state.diagnostics());
        return new TestCoverageView(view.status(), view.subjectId(), view.subjectKind(), view.direction(),
                view.entries(), view.notes(), view.truncated(), view.omittedCount(), view.followupHandle(),
                view.pageInfo(), view.packingEvidence(), List.copyOf(merged), view.coverageSummary());
    }

    /** Non-blank generation id for the diagnostics stamped at the honest-empty seams (feature 200). */
    private static String generationId(GraphSnapshot snapshot) {
        String id = snapshot.graphGenerationId();
        return id == null || id.isBlank() ? "not-indexed" : id;
    }

    // ===== direction = covers (subject is a test.junit.method) =====

    private TestCoverageView coversFromTest(GraphSnapshot snapshot, String subjectId, String kind,
                                            String generationId) {
        List<CoverageEntry> callEntries = new ArrayList<>();
        Set<String> coveredTargetIds = new HashSet<>();
        Set<String> coveredDeclaringClassIds = new HashSet<>();
        int interfaceAmbiguity = 0;

        // Existing direct path: calls hung directly off the test artifact id.
        interfaceAmbiguity += addCallTargets(snapshot, subjectId, callEntries, coveredTargetIds,
                coveredDeclaringClassIds);
        // Feature 118 (augment, not replace): a test's call evidence really lives on its java.method
        // sibling — follow the same_method_as edge and union the sibling's calls (deduped by target id).
        for (Link link : snapshot.linksFrom(subjectId)) {
            if (!LINK_SAME_METHOD_AS.equals(link.type())) {
                continue;
            }
            interfaceAmbiguity += addCallTargets(snapshot, link.targetId(), callEntries, coveredTargetIds,
                    coveredDeclaringClassIds);
        }

        List<CoverageEntry> namingEntries = new ArrayList<>();
        int dropped = 0;
        Set<String> seenNaming = new HashSet<>();
        for (Link link : snapshot.linksFrom(subjectId)) {
            if (!LINK_TESTS.equals(link.type())) {
                continue;
            }
            String targetId = link.targetId();
            Optional<Artifact> target = snapshot.artifact(targetId);
            if (target.isEmpty()) {
                continue;
            }
            String targetKind = target.get().kind();
            if (!KIND_JAVA_CLASS.equals(targetKind) && !KIND_JAVA_METHOD.equals(targetKind)) {
                continue;
            }
            // FR-005: drop a naming-only signal already covered by call evidence (same target, or the
            // class whose method already has call evidence).
            if (coveredTargetIds.contains(targetId)
                    || (KIND_JAVA_CLASS.equals(targetKind) && coveredDeclaringClassIds.contains(targetId))) {
                dropped++;
                continue;
            }
            if (seenNaming.add(targetId)) {
                namingEntries.add(new CoverageEntry(targetId, targetKind, name(target.get()),
                        TestCoverageView.EVIDENCE_NAMING, Confidence.HEURISTIC.name(), false));
            }
        }
        return assemble(subjectId, kind, TestCoverageView.DIRECTION_COVERS, callEntries, namingEntries,
                interfaceAmbiguity, dropped, generationId);
    }

    /**
     * Feature 118 — append production {@code java.method} call-evidence targets reached from {@code fromId}
     * (the test artifact itself OR its java.method sibling). Returns the count of interface-declared
     * targets seen (for the existing interface-ambiguity note). Bounded: {@link GraphSnapshot#linksFrom}
     * only. Dedupes by target id and records declaring classes (so naming-only class entries are dropped).
     */
    private int addCallTargets(GraphSnapshot snapshot, String fromId, List<CoverageEntry> callEntries,
                              Set<String> coveredTargetIds, Set<String> coveredDeclaringClassIds) {
        int interfaceAmbiguity = 0;
        for (Link link : snapshot.linksFrom(fromId)) {
            if (!LINK_CALLS.equals(link.type())) {
                continue;
            }
            String targetId = link.targetId();
            Optional<Artifact> target = snapshot.artifact(targetId);
            if (target.isEmpty() || !KIND_JAVA_METHOD.equals(target.get().kind())) {
                continue; // only production java.method targets are coverage (ctors/non-prod ignored).
            }
            boolean iface = declaringTypeIsInterface(snapshot, targetId);
            if (iface) {
                interfaceAmbiguity++;
            }
            if (coveredTargetIds.add(targetId)) {
                callEntries.add(new CoverageEntry(targetId, KIND_JAVA_METHOD, name(target.get()),
                        TestCoverageView.EVIDENCE_CALL, link.confidence().name(), iface));
                String declaringClass = declaringClassId(snapshot, targetId);
                if (declaringClass != null) {
                    coveredDeclaringClassIds.add(declaringClass);
                }
            }
        }
        return interfaceAmbiguity;
    }

    /** Feature 118 — add a covering test.junit.method entry once (deduped by test id). */
    private void creditCoveringTest(String testId, Artifact test, String confidence,
                                    List<CoverageEntry> callEntries, Set<String> coveringTestIds) {
        if (coveringTestIds.add(testId)) {
            callEntries.add(new CoverageEntry(testId, KIND_TEST_METHOD, name(test),
                    TestCoverageView.EVIDENCE_CALL, confidence, false));
        }
    }

    // ===== direction = covered_by (subject is a java.method) =====

    private TestCoverageView coveredByForMethod(GraphSnapshot snapshot, String subjectId, String kind,
                                                String generationId) {
        List<CoverageEntry> callEntries = new ArrayList<>();
        Set<String> coveringTestIds = new HashSet<>();
        collectCoveringTests(snapshot, subjectId, callEntries, coveringTestIds);
        List<CoverageEntry> namingEntries = new ArrayList<>();
        int dropped = 0;
        Set<String> seenNaming = new HashSet<>();
        for (Link link : snapshot.linksTo(subjectId)) {
            if (!LINK_TESTS.equals(link.type())) {
                continue;
            }
            String sourceId = link.sourceId();
            Optional<Artifact> source = snapshot.artifact(sourceId);
            if (source.isEmpty() || !KIND_TEST_METHOD.equals(source.get().kind())) {
                continue;
            }
            if (coveringTestIds.contains(sourceId)) {
                dropped++;
                continue;
            }
            if (seenNaming.add(sourceId)) {
                namingEntries.add(new CoverageEntry(sourceId, KIND_TEST_METHOD, name(source.get()),
                        TestCoverageView.EVIDENCE_NAMING, Confidence.HEURISTIC.name(), false));
            }
        }
        return assemble(subjectId, kind, TestCoverageView.DIRECTION_COVERED_BY, callEntries, namingEntries,
                0, dropped, generationId);
    }

    /**
     * Feature 118 / 207 (I-1) — APPEND the covering {@code test.junit.method}s of one production
     * {@code java.method} ({@code memberId}) into the caller-supplied SHARED accumulators
     * ({@code callEntries} + {@code coveringTestIds}), so dedup-by-covering-test-id holds across members of a
     * class rollup. Consumes the inbound {@code calls} edges directly (test caller) plus the 118
     * {@code same_method_as} sibling path; never re-resolves. Bounded: {@link GraphSnapshot#linksTo} only.
     */
    private void collectCoveringTests(GraphSnapshot snapshot, String memberId, List<CoverageEntry> callEntries,
                                      Set<String> coveringTestIds) {
        for (Link link : snapshot.linksTo(memberId)) {
            if (!LINK_CALLS.equals(link.type())) {
                continue;
            }
            String sourceId = link.sourceId();
            Optional<Artifact> source = snapshot.artifact(sourceId);
            if (source.isEmpty()) {
                continue;
            }
            String sourceKind = source.get().kind();
            if (KIND_TEST_METHOD.equals(sourceKind)) {
                // Existing direct path: the caller is itself a test.junit.method.
                creditCoveringTest(sourceId, source.get(), link.confidence().name(), callEntries,
                        coveringTestIds);
            } else if (KIND_JAVA_METHOD.equals(sourceKind)) {
                // Feature 118 (augment): the caller is a test's java.method sibling — credit the
                // test reached via the inbound same_method_as edge (NOT the sibling). Bounded linksTo.
                for (Link sibling : snapshot.linksTo(sourceId)) {
                    if (!LINK_SAME_METHOD_AS.equals(sibling.type())) {
                        continue;
                    }
                    String testId = sibling.sourceId();
                    Optional<Artifact> test = snapshot.artifact(testId);
                    if (test.isEmpty() || !KIND_TEST_METHOD.equals(test.get().kind())) {
                        continue;
                    }
                    creditCoveringTest(testId, test.get(), link.confidence().name(), callEntries,
                            coveringTestIds);
                }
            }
        }
    }

    // ===== direction = covered_by (subject is a java.class — member call-evidence union + naming fallback) =====

    /**
     * Feature 207 (I-1) — union the call-evidence covering tests of the class's DECLARED members, then add the
     * naming-only class {@code tests} tier as a fallback. The redundant-naming drop rule (FR-005) suppresses a
     * naming-only class edge whose covering test already contributes call evidence; when NO member has call
     * evidence the naming-only tier is returned exactly as before. Bounded: {@code declares}/{@code linksTo}
     * only; {@link #assemble} runs ONCE so cap/sort/Notes/truncation/follow-up are preserved.
     */
    private TestCoverageView coveredByForClass(GraphSnapshot snapshot, String subjectId, String kind,
                                               String generationId) {
        // (1) member call-evidence union — one SHARED accumulator across declared members (dedup by test id).
        List<CoverageEntry> callEntries = new ArrayList<>();
        Set<String> coveringTestIds = new HashSet<>();
        for (Link link : snapshot.linksFrom(subjectId)) {
            if (!LINK_DECLARES.equals(link.type())) {
                continue;
            }
            String memberId = link.targetId();
            Optional<Artifact> member = snapshot.artifact(memberId);
            if (member.isEmpty() || !KIND_JAVA_METHOD.equals(member.get().kind())) {
                continue; // only production java.method members carry call coverage.
            }
            collectCoveringTests(snapshot, memberId, callEntries, coveringTestIds);
        }

        // (2) naming-only class tier — drop entries redundant with call evidence (FR-005 / FR-004).
        List<CoverageEntry> namingEntries = new ArrayList<>();
        int dropped = 0;
        Set<String> seen = new HashSet<>();
        for (Link link : snapshot.linksTo(subjectId)) {
            if (!LINK_TESTS.equals(link.type())) {
                continue;
            }
            String sourceId = link.sourceId();
            Optional<Artifact> source = snapshot.artifact(sourceId);
            if (source.isEmpty() || !KIND_TEST_METHOD.equals(source.get().kind())) {
                continue;
            }
            if (coveringTestIds.contains(sourceId)) {
                dropped++;
                continue;
            }
            if (seen.add(sourceId)) {
                namingEntries.add(new CoverageEntry(sourceId, KIND_TEST_METHOD, name(source.get()),
                        TestCoverageView.EVIDENCE_NAMING, Confidence.HEURISTIC.name(), false));
            }
        }
        return assemble(subjectId, kind, TestCoverageView.DIRECTION_COVERED_BY, callEntries, namingEntries,
                0, dropped, generationId);
    }

    // ===== assembly: sort, cap, size-enforce =====

    private TestCoverageView assemble(String subjectId, String subjectKind, String direction,
                                      List<CoverageEntry> callEntries, List<CoverageEntry> namingEntries,
                                      int interfaceAmbiguity, int droppedRedundantNaming, String generationId) {
        List<CoverageEntry> all = new ArrayList<>(callEntries.size() + namingEntries.size());
        all.addAll(callEntries);
        all.addAll(namingEntries);
        all.sort(ENTRY_ORDER);

        int total = all.size();
        boolean truncated = !sliceAfterDiagnostics && total > MAX_COVERAGE_ENTRIES;
        List<CoverageEntry> capped = truncated ? new ArrayList<>(all.subList(0, MAX_COVERAGE_ENTRIES)) : all;
        int omitted = truncated ? total - MAX_COVERAGE_ENTRIES : 0;
        String followup = truncated && !capped.isEmpty()
                ? subjectId + "@after=" + capped.get(capped.size() - 1).targetId()
                : null;

        Notes notes = countNotes(capped, interfaceAmbiguity, droppedRedundantNaming);
        // Feature 200 — a resolved coverable subject (it reached this assembly seam) with zero entries is an
        // honest no-entries result: attach the INFO no_entries diagnostic naming the subject (FR-003). A
        // non-empty result carries no coverage diagnostic.
        List<Diagnostic> diagnostics = new ArrayList<>(all.isEmpty()
                ? List.of(coverageDiagnostic(TestCoverageDiagnosticCodes.NO_ENTRIES,
                        "No covering entries were found for " + subjectId + ".", subjectId, generationId))
                : List.of());
        // Feature 259 lane (caveat) — append the recall lower-bound caveat when this subject has NO
        // call-evidence coverage (zero entries OR naming-only) AND a persisted recall-incompleteness signal
        // is present (truth table: an EXACT/call-evidence entry suppresses it). Keyed ONLY on link-absence +
        // the generic signal — no framework name (Principle I / FR-013/FR-016/FR-018).
        if (recallSignalPresent && notes.callEvidenceCount() == 0) {
            diagnostics.add(recallLowerBound(subjectId, generationId));
        }
        List<Diagnostic> diagnosticsView = List.copyOf(diagnostics);
        TestCoverageView view = new TestCoverageView(TestCoverageView.STATUS_OK, subjectId, subjectKind,
                direction, List.copyOf(capped), notes, truncated, omitted, followup, diagnosticsView);
        // Feature 156 (G2-C1/G2-H2, OBSERVABILITY-ONLY): a degenerate-scoreBasis packingEvidence on the
        // EXISTING count-cap truncation. The kept set + order are UNCHANGED (no P, no reorder).
        if (truncated) {
            view = view.withPackingEvidence(degenerateEvidence(capped, all.subList(MAX_COVERAGE_ENTRIES, total),
                    omitted, 0));
        }
        // Feature 230 (I4 / FR-019): compute the coverageSummary over the FULL pre-cap, already-ENTRY_ORDER
        // -sorted `all` list, then ATTACH it LATE — after enforceResponseSize + withPageInfo — so it reflects
        // the full set yet survives the byte-ceiling rebuild + the pageInfo copy. Absent on empty (AC3).
        TestCoverageView.CoverageSummary summary = CoverageSummaryBuilder.build(all);
        // The client path must see final diagnostics and the full summary before checking wire bytes.
        if (sliceAfterDiagnostics) return all.isEmpty() ? withPageInfo(view) : view.withCoverageSummary(summary);
        return withPageInfo(enforceResponseSize(view, all)).withCoverageSummary(summary);
    }

    /**
     * Defense-in-depth on top of the count cap: if the serialized payload still exceeds
     * {@link #RESPONSE_SIZE_CEILING} (pathologically long ids/names), drop the lowest-ranked entries
     * deterministically until it fits, re-marking truncated/omittedCount/followupHandle.
     */
    private static TestCoverageView enforceResponseSize(TestCoverageView view, List<CoverageEntry> allSorted) {
        if (serializedSize(view) <= RESPONSE_SIZE_CEILING) {
            return view;
        }
        List<CoverageEntry> kept = new ArrayList<>(view.entries());
        TestCoverageView candidate = view;
        int total = allSorted.size();
        int byteTrims = 0;
        while (serializedSize(candidate) > RESPONSE_SIZE_CEILING && !kept.isEmpty()) {
            kept.remove(kept.size() - 1); // observability-only surface: keep the EXISTING display-last trim
            byteTrims++;
            int omitted = total - kept.size();
            String followup = kept.isEmpty()
                    ? null
                    : view.subjectId() + "@after=" + kept.get(kept.size() - 1).targetId();
            // Feature 156 (G2.5-M2): rebuild the degenerate packingEvidence on the BYTE-ceiling truncation too.
            PackingEvidence evidence = degenerateEvidence(kept, allSorted.subList(kept.size(), total),
                    omitted, byteTrims);
            candidate = new TestCoverageView(view.status(), view.subjectId(), view.subjectKind(),
                    view.direction(), List.copyOf(kept),
                    countNotes(kept, view.notes().interfaceAmbiguityCount(),
                            view.notes().droppedRedundantNaming()),
                    true, omitted, followup, view.pageInfo(), evidence, view.diagnostics());
        }
        return candidate;
    }

    /**
     * Feature 156 (G2-H4/G2.5-M1, OBSERVABILITY-ONLY) — build the DEGENERATE-{@code scoreBasis} packing
     * evidence for coverage's existing truncation. coverage multiplicity is structurally 1, so the basis is
     * NEVER {@code "multiplicity"}: {@code "confidence"} when ≥1 confidence band varies across the truncated
     * set, else {@code "none"} (single band). {@code topDropped[].score} is the dropped entry's integer
     * {@code confidenceRank} (NOT a fabricated P, NOT 0); {@code minKeptScore}/{@code maxDroppedScore} carry
     * the boundary {@code confidenceRank} (omitted when {@code "none"}). DEFAULT weights echo (no handle).
     */
    static PackingEvidence degenerateEvidence(List<CoverageEntry> kept, List<CoverageEntry> dropped,
                                                      int omitted, int byteTrimmed) {
        Set<Integer> bands = new java.util.HashSet<>();
        for (CoverageEntry e : kept) {
            bands.add(confidenceRank(e.confidence()));
        }
        for (CoverageEntry e : dropped) {
            bands.add(confidenceRank(e.confidence()));
        }
        boolean varies = bands.size() > 1;
        PackingEvidence.Builder b = PackingEvidence.builder(varies ? "confidence" : "none")
                .truncated(true).kept(kept.size()).dropped(omitted).byteTrimmed(byteTrimmed);
        for (CoverageEntry e : dropped) {
            b.addDropped(e.targetId(), confidenceRank(e.confidence()));
        }
        if (varies) {
            if (!kept.isEmpty()) {
                b.minKeptScore(confidenceRank(kept.get(kept.size() - 1).confidence()));
            }
            if (!dropped.isEmpty()) {
                b.maxDroppedScore(confidenceRank(dropped.get(0).confidence()));
            }
        }
        return b.build();
    }

    static Notes countNotes(List<CoverageEntry> entries, int interfaceAmbiguity,
                                    int droppedRedundantNaming) {
        int call = 0;
        int naming = 0;
        for (CoverageEntry entry : entries) {
            if (TestCoverageView.EVIDENCE_CALL.equals(entry.evidence())) {
                call++;
            } else {
                naming++;
            }
        }
        return new Notes(call, naming, interfaceAmbiguity, droppedRedundantNaming);
    }

    private static int serializedSize(TestCoverageView view) {
        try {
            return JSON.writeValueAsBytes(view).length;
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            return 0;
        }
    }

    // ===== ordering (FR-006) =====

    private static final Comparator<CoverageEntry> ENTRY_ORDER =
            Comparator.<CoverageEntry>comparingInt(e -> evidenceRank(e.evidence()))
                    .thenComparingInt(e -> confidenceRank(e.confidence()))
                    .thenComparing(CoverageEntry::targetId);

    private static int evidenceRank(String evidence) {
        return TestCoverageView.EVIDENCE_CALL.equals(evidence) ? 0 : 1;
    }

    private static int confidenceRank(String confidence) {
        return switch (confidence) {
            case "EXACT" -> 0;
            case "INFERRED" -> 1;
            default -> 2; // HEURISTIC
        };
    }

    // ===== declaring-type traversal (graph-only; preserves decoupling) =====

    /** The declaring type id of {@code methodId} via the {@code declares} edge ({@code type --declares--> member}). */
    private static String declaringClassId(GraphSnapshot snapshot, String methodId) {
        for (Link link : snapshot.linksTo(methodId)) {
            if (LINK_DECLARES.equals(link.type())) {
                return link.sourceId();
            }
        }
        return null;
    }

    private static boolean declaringTypeIsInterface(GraphSnapshot snapshot, String methodId) {
        String declaringId = declaringClassId(snapshot, methodId);
        if (declaringId == null) {
            return false;
        }
        return snapshot.artifact(declaringId)
                .map(artifact -> KIND_JAVA_INTERFACE.equals(artifact.kind()))
                .orElse(false);
    }

    private static String name(Artifact artifact) {
        String n = artifact.name();
        return n == null ? "" : n;
    }

    // ===== envelopes =====

    private TestCoverageView empty(String subjectId, String subjectKind, String direction, String generationId) {
        // Feature 200 — the no-coverage-direction fallback seam: the subject's kind has no covers/covered_by
        // direction at all, a DISTINCT honest-empty reason from no_entries (FR-004).
        List<Diagnostic> diagnostics = List.of(coverageDiagnostic(
                TestCoverageDiagnosticCodes.SUBJECT_NOT_COVERABLE,
                "Subject kind " + subjectKind + " is not coverable in the requested direction.", subjectId,
                generationId));
        return withPageInfo(new TestCoverageView(TestCoverageView.STATUS_OK, subjectId, subjectKind, direction,
                List.of(), new Notes(0, 0, 0, 0), false, 0, null, diagnostics));
    }

    /**
     * Feature 345 (T069/T070, FR-024/FR-025) — a BOUND generation that holds zero artifacts.
     *
     * <p>Feature 200's javadoc on {@link #notIndexed} mandates that the not-indexed envelope stay
     * diagnostic-free, and that decision stands for everything it was written about: an unbound project,
     * an unreadable snapshot, an unknown subject in a populated generation. This feature narrows it by
     * one case, and narrowing it is the point rather than an accident — a generation the index-state
     * surface publishes as {@code INVALID} with a full explanation must not be described by this surface
     * as "not indexed", silently.
     *
     * <p>Status is {@code ok} because {@link TestCoverageView#indexed()} is what every consumer of this
     * model branches on, and FR-024's answer for this generation is "indexed". Kind and direction stay
     * blank: nothing resolved, so claiming either would be invention.
     */
    private TestCoverageView boundEmpty(String subjectId, String generationId, IndexStateSignal state) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        diagnostics.add(coverageDiagnostic(TestCoverageDiagnosticCodes.GENERATION_EMPTY,
                "This generation is bound and readable but holds no artifacts, so no subject can be "
                        + "resolved against it. This is an empty index, NOT an absence of tests.",
                subjectId, generationId));
        // FR-025: the index-state surface's own explanation, copied rather than re-worded.
        diagnostics.addAll(state.diagnostics());
        return withPageInfo(new TestCoverageView(TestCoverageView.STATUS_OK, subjectId, "", "",
                List.of(), new Notes(0, 0, 0, 0), false, 0, null, List.copyOf(diagnostics)));
    }

    // Feature 200 — notIndexed() MUST stay diagnostic-free (the new diagnostics apply only to bound,
    // successfully-resolved empty results — FR-005); the default empty diagnostics list does that.
    // Feature 345 narrows the SET OF INPUTS that reach it (see boundEmpty), never this property.
    private TestCoverageView notIndexed(String subjectId) {
        return withPageInfo(new TestCoverageView(TestCoverageView.STATUS_NOT_INDEXED,
                subjectId == null ? "" : subjectId, "", "", List.of(), new Notes(0, 0, 0, 0), false, 0, null));
    }

    /**
     * Feature 259 lane (caveat) — true when ANY supplied persisted diagnostic is a generic
     * recall-incompleteness signal. Matches by the GENERIC suffix convention ONLY (no framework name).
     */
    private static boolean hasRecallSignal(List<Diagnostic> persistedRecallSignals) {
        if (persistedRecallSignals == null || persistedRecallSignals.isEmpty()) {
            return false;
        }
        for (Diagnostic diagnostic : persistedRecallSignals) {
            if (diagnostic != null
                    && TestCoverageDiagnosticCodes.isRecallIncompleteSignal(diagnostic.code())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Feature 259 lane (caveat) — the recall lower-bound caveat: a WARN {@link Diagnostic} with a stable
     * code, a bounded honesty message, and a concrete recovery {@code recommendedAction} an agent can run.
     */
    private static Diagnostic recallLowerBound(String subjectId, String generationId) {
        return new Diagnostic(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND, DiagnosticSeverity.WARN,
                "Test coverage is a recall LOWER BOUND for " + subjectId
                        + ": the absence of a tests link means NO link was found, NEVER that no test exists "
                        + "(the index recorded incomplete test-link recall).",
                List.of(subjectId == null ? "" : subjectId), null, List.of(),
                "Search the test source tree by naming convention and inspect base-class/suite test idioms "
                        + "before concluding the subject is untested.",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                TestCoverageDiagnosticCodes.PRODUCER);
    }

    /** Feature 200 — build an INFO coverage diagnostic naming the subject, stamped with the registry producer. */
    private static Diagnostic coverageDiagnostic(String code, String message, String subjectId,
                                                 String generationId) {
        return new Diagnostic(code, DiagnosticSeverity.INFO, message,
                List.of(subjectId == null ? "" : subjectId), null, List.of(), null,
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                TestCoverageDiagnosticCodes.PRODUCER);
    }

    /**
     * Feature 083: attach the unified {@link PageInfo} envelope. Coverage is a COUNT-/BYTE-CAP tool —
     * the {@code @after=<last kept id>} follow-up reaches every dropped entry, so nothing reachable is
     * skipped and {@code omittedCount = total − returned}. It pages via the follow-up handle, NOT a cursor
     * (cursor is null even when {@code hasMore=true}). CONCISE is a documented NO-OP for coverage.
     */
    private static TestCoverageView withPageInfo(TestCoverageView view) {
        int returned = view.entries().size();
        int total = returned + view.omittedCount();
        int byteEstimate = ResponseEstimator.coverageBytes(view.entries());
        PageInfo pageInfo = new PageInfo(total, returned, view.truncated(), view.omittedCount(),
                null, byteEstimate, ResponseEstimator.tokens(byteEstimate));
        return view.withPageInfo(pageInfo);
    }
}
