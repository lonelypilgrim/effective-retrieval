package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 197 (T009, plan Q6) — per-row engine-level units for the FR-004 truth table at
 * {@code step()} (with the dataStoresReached and impact equivalents covered by the parity/pin
 * suites), the defensive both-miss WARN with today's EXACT bytes, the WARN emission point relative
 * to page-level diagnostics, the removed-oversized-step diagnostics-remain quirk
 * ({@code FlowExplanationEngine.page} truncation loop), and the {@code flow.missing_evidence}
 * untouched pin.
 *
 * <p>"L" = the {@code artifactLookup} (Lucene+legacy) result, "S" = {@code snapshot.artifact}.
 * Rows 2 and 4 are DEFENSIVE (a real built snapshot drops dangling links — see
 * {@code SnapshotMembershipInvariantTest}); they are reachable here only via the fixture's stub
 * snapshot with fabricated dangling links.
 */
class FlowEngineTruthTableTest {

    private static final String GEN = TraversalTailFixture.GENERATION;
    private static final String ENTRY = "java.class:truth.Entry";
    private static final String TARGET = "java.class:truth.Target";

    private static Artifact entryArtifact() {
        return TraversalTailFixture.artifact(ENTRY, "java.class", "Entry", "truth.Entry", "role.entry",
                "src/truth/Entry.java:L1-L3");
    }

    private static Artifact targetArtifact(String name, String sourceLocation) {
        return TraversalTailFixture.artifact(TARGET, "java.class", name, "truth.Target", "role.service",
                sourceLocation);
    }

    private static FlowExplanationResult explain(GraphSnapshot snapshot,
                                                 Function<String, Optional<Artifact>> lookup) {
        return new FlowExplanationEngine().explain(new FlowExplanationQuery(ENTRY), snapshot, lookup,
                GenerationFreshnessState.CURRENT, GEN, List.of());
    }

    // ------------------------------------------------------------------ rows 1-4

    @Test
    void row1LuceneHitSnapshotHitServesTheArtifactWithNoWarnAndNoLookup() {
        Artifact target = targetArtifact("Target", "src/truth/Target.java:L1-L3");
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact(), target),
                List.of(TraversalTailFixture.link(ENTRY, TARGET, "calls")));
        AtomicInteger lookups = new AtomicInteger();
        FlowExplanationResult result = explain(snapshot, id -> {
            lookups.incrementAndGet();
            return Optional.of(target);
        });
        FlowStep step = result.steps().getFirst();
        assertThat(step.artifactKind()).isEqualTo("java.class");
        assertThat(step.displayName()).isEqualTo("Target");
        assertThat(step.architecturalRole()).isEqualTo("role.service");
        assertThat(step.sourceLocation()).isEqualTo("src/truth/Target.java:L1-L3");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
        // Snapshot-first: the (hit-capable) lookup is never consulted on a snapshot hit.
        assertThat(lookups.get()).isZero();
    }

    @Test
    void row2LuceneHitSnapshotMissDefensiveFallbackServesTheLuceneRecordWithNoWarn() {
        Artifact luceneOnly = targetArtifact("LuceneOnly", "lucene/truth/Target.java:L1-L3");
        // Dangling link: TARGET is NOT a registered snapshot artifact (stub-only shape).
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact()),
                List.of(TraversalTailFixture.link(ENTRY, TARGET, "calls")));
        FlowExplanationResult result = explain(snapshot, id -> Optional.of(luceneOnly));
        FlowStep step = result.steps().getFirst();
        assertThat(step.displayName()).isEqualTo("LuceneOnly");
        assertThat(step.sourceLocation()).isEqualTo("lucene/truth/Target.java:L1-L3");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
    }

    @Test
    void row3LuceneMissSnapshotHitServesTheSnapshotRecordWithNoWarnUnderTheNewRule() {
        Artifact snapshotOnly = targetArtifact("SnapshotOnly", "snapshot/truth/Target.java:L1-L3");
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact(), snapshotOnly),
                List.of(TraversalTailFixture.link(ENTRY, TARGET, "calls")));
        AtomicInteger lookups = new AtomicInteger();
        FlowExplanationResult result = explain(snapshot, id -> {
            lookups.incrementAndGet();
            return Optional.empty();
        });
        FlowStep step = result.steps().getFirst();
        assertThat(step.displayName()).isEqualTo("SnapshotOnly");
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
        assertThat(lookups.get()).isZero();
    }

    @Test
    void row4BothMissServesUnknownDefaultsAndTheWarnWithTodaysExactBytes() {
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact()),
                List.of(TraversalTailFixture.link(ENTRY, TARGET, "calls")));
        FlowExplanationResult result = explain(snapshot, id -> Optional.empty());

        FlowStep step = result.steps().getFirst();
        assertThat(step.artifactKind()).isEqualTo("unknown");
        assertThat(step.displayName()).isEqualTo(TARGET);
        assertThat(step.qualifiedName()).isEqualTo("");
        assertThat(step.architecturalRole()).isEqualTo("role.unknown");
        assertThat(step.sourceLocation()).isNull();

        Diagnostic warn = result.diagnostics().stream()
                .filter(d -> FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL.equals(d.code()))
                .findFirst().orElseThrow();
        assertThat(warn.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(warn.message()).isEqualTo("Artifact detail was missing; graph snapshot metadata was used.");
        assertThat(warn.affectedArtifactIds()).containsExactly(TARGET);
        assertThat(warn.details()).isEqualTo(Map.of("artifactId", TARGET));
        assertThat(warn.recommendedAction())
                .isEqualTo("Inspect the flow request, controls, index freshness, or graph snapshot.");
        assertThat(warn.generationId()).isEqualTo(GEN);
        assertThat(warn.producer()).isEqualTo("core-runtime");
    }

    // ------------------------------------------------------------------ emission point & quirks

    /**
     * The WARN is emitted per-step DURING page iteration, appended to the MAIN diagnostics list,
     * BEFORE the page-level diagnostics (e.g. {@code flow.response_truncated}) are appended — the
     * diagnostics-array ORDER contract the inversion must not move.
     */
    @Test
    void warnIsEmittedPerStepDuringPageIterationBeforePageLevelDiagnostics() {
        String secondTarget = "java.class:truth.Target2";
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact()),
                List.of(TraversalTailFixture.link(ENTRY, TARGET, "calls"),
                        TraversalTailFixture.link(ENTRY, secondTarget, "calls")));
        RetrievalControls defaults = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(defaults.minScore(), 1,
                defaults.maxResponseSize(), defaults.maxHops(), defaults.maxDepth(),
                defaults.bm25MaxCandidates(), defaults.includeLowConfidence(), Set.of(), Set.of());
        FlowExplanationResult result = new FlowExplanationEngine().explain(
                new FlowExplanationQuery(ENTRY, controls, null), snapshot, id -> Optional.empty(),
                GenerationFreshnessState.CURRENT, GEN, List.of());

        List<String> codes = result.diagnostics().stream().map(Diagnostic::code).toList();
        int warnIndex = codes.indexOf(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL);
        int truncatedIndex = codes.indexOf(FlowDiagnosticCodes.RESPONSE_TRUNCATED);
        assertThat(warnIndex).isNotNegative();
        assertThat(truncatedIndex).isNotNegative();
        assertThat(warnIndex)
                .as("the per-step WARN must precede the page-level truncation diagnostic")
                .isLessThan(truncatedIndex);
        // Exactly ONE WARN: only the PAGED step (maxResults=1) is rendered, not the full accepted set.
        assertThat(codes.stream().filter(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL::equals)).hasSize(1);
    }

    /**
     * The page() truncation quirk: a single oversized step is REMOVED from the page AFTER its
     * per-step diagnostics were appended to the main list — the diagnostics REMAIN
     * ({@code FlowExplanationEngine.page} remove-last loop). Pinned with a both-miss oversized
     * target so the step emits the WARN and is then dropped on byte bound.
     */
    @Test
    void removedOversizedStepKeepsItsAlreadyAppendedDiagnostics() {
        String hugeTarget = "java.class:truth." + "VeryLongTargetName".repeat(40);
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact()),
                List.of(TraversalTailFixture.link(ENTRY, hugeTarget, "calls")));
        RetrievalControls defaults = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(defaults.minScore(), defaults.maxResults(),
                400, defaults.maxHops(), defaults.maxDepth(), defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(), Set.of(), Set.of());
        FlowExplanationResult result = new FlowExplanationEngine().explain(
                new FlowExplanationQuery(ENTRY, controls, null), snapshot, id -> Optional.empty(),
                GenerationFreshnessState.CURRENT, GEN, List.of());

        assertThat(result.steps()).as("the oversized step is removed").isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .as("its already-appended WARN remains (the quirk)")
                .contains(FlowDiagnosticCodes.MISSING_ARTIFACT_DETAIL)
                .contains(FlowDiagnosticCodes.RESPONSE_ITEM_EXCEEDS_BOUND);
    }

    /**
     * {@code flow.missing_evidence} untouched pin: the diagnostic is LINK-derived (fires on empty
     * link evidence), not lookup-derived — and the {@link Link} record REJECTS empty evidence at
     * construction, so the branch is by-construction defensive on every snapshot-built or
     * Lucene-sourced link. Feature 197 does not move that code; this pin documents its
     * reachability boundary as executable truth.
     */
    @Test
    void missingEvidenceIsLinkConstructionDefensiveAndUntouched() {
        assertThatThrownBy(() -> new Link("x|calls|y", "java.class:x", "java.class:y", "calls",
                io.effective.retrieval.core.api.model.Confidence.EXACT, "r", Map.of(), "p", GEN,
                List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("link evidence is required");
        // And a normal evidence-carrying step emits NO missing_evidence.
        Artifact target = targetArtifact("Target", "src/truth/Target.java:L1-L3");
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact(), target),
                List.of(TraversalTailFixture.link(ENTRY, TARGET, "calls")));
        FlowExplanationResult result = explain(snapshot, id -> Optional.of(target));
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.MISSING_EVIDENCE);
    }

    // ------------------------------------------------------------------ dataStores defensive row

    /** dataStoresReached over a both-miss (dangling) db.table edge: silently skipped, NO diagnostic. */
    @Test
    void dataStoresReachedSkipsBothMissTargetsWithoutAnyDiagnostic() {
        String danglingTable = "db.table:truth_missing";
        GraphSnapshot snapshot = TraversalTailFixture.stubSnapshot(GEN,
                List.of(entryArtifact()),
                List.of(TraversalTailFixture.link(ENTRY, danglingTable, "reads")));
        // Lookup misses too — but maxResults is large so the step WARN (row 4) still fires for the
        // PAGED step; dataStores itself contributes nothing and no dataStores diagnostic appears.
        FlowExplanationResult result = explain(snapshot, id -> Optional.empty());
        assertThat(result.dataStoresReached()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(FlowDiagnosticCodes.DATA_STORES_TRUNCATED);
    }

}
