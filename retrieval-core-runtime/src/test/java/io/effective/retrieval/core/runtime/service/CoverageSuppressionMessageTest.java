package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.explain.TraverseWhyNot;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (final review round 3, C1 + I2) — <b>what the suppression actually SAYS</b>.
 *
 * <h2>The defect</h2>
 *
 * <p>{@code index.coverage_violation} carries TWO different facts about a generation: FR-014, an active
 * extractor's run FAILED (the generation still holds its other extractors' artifacts — camel, 302 324
 * artifacts at 80 % completeness, is this shape), and FR-015, the generation published NOTHING at all.
 * {@code ExplainRelatedFormatter} selected its sentence by testing for the CODE, and the one sentence it
 * had was written for FR-015: <i>"This generation produced nothing from files its own extractors
 * matched"</i>. Emitted for FR-014 that is a confident false statement about the index, published on the
 * wire by the feature whose thesis is that the system must stop making them.
 *
 * <p>Nothing caught it because the only cell driving that branch asserted the reason CODE and never the
 * message: {@code produced nothing from files} occurred at exactly one production line and in zero tests.
 * A message an agent reads and no test reads is a message that can say anything.
 *
 * <h2>Why the assertions are phrase-level rather than whole-string</h2>
 *
 * <p>Each cell asserts the phrase that is TRUE ONLY of its kind and the phrase that is true only of the
 * OTHER kind, in both directions. A whole-string pin would go red on any rewording and would then be
 * relaxed; a one-directional pin ("contains the right phrase") passes against an implementation that
 * emits BOTH sentences, which is the cheap repair this shape has to exclude.
 *
 * <h2>FR-033's census figure (I2)</h2>
 *
 * <p>FR-033: <i>"The suppression message MUST carry the census figure, so the agent is told how much was
 * indexed."</i> {@code impact} and {@code query_graph} carry a {@code List<Diagnostic>} and got it for
 * free. {@code explain_related} and {@code traverse} carry a list of CODE STRINGS, so the numerator and
 * denominator were absent from their whole payload — the requirement was met on half the surface set it
 * names. Both now build the message from the served status's diagnostics, which state the kind and the
 * figure at construction time.
 */
class CoverageSuppressionMessageTest {

    /** True only of FR-014. The census-missing / implausible shapes must never produce it. */
    private static final String RECORDED_FAILURE_PHRASE = "Extractors whose run failed";

    /** True only of FR-015 — and the exact claim the shipped sentence made about BOTH kinds. */
    private static final String WHOLE_INDEX_ZERO_PHRASE =
            "Extractors whose type domain matched files but which produced nothing";

    // ─────────────────────────────────────── explain_related: the message states the right kind ──

    @Test
    void explainRelatedNamesTheRecordedFailureAndNeverClaimsTheGenerationProducedNothing(
            @TempDir Path project) {
        // The camel shape, and the ONLY one that reproduces in the wild: a generation that DOES hold
        // artifacts (2 of them, from 2 of the 2 files an active type domain matched) with one extractor
        // recorded FAILED beside a producing one.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());
        ProofTrace trace = new ExplainRelatedFormatter(service, null).formatTargetMode(
                ExplainRelatedRequest.of(CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason()).isEqualTo(WhyNot.ABSENCE_NOT_TRUSTWORTHY);
        assertThat(trace.whyNot().message())
                .as("the sentence that shipped said this generation produced nothing; it published 2 "
                        + "artifacts from 2 of its 2 matched files")
                .contains(RECORDED_FAILURE_PHRASE)
                .contains(CoverageServiceFixture.FAILING)
                .doesNotContain(WHOLE_INDEX_ZERO_PHRASE)
                .doesNotContain("produced nothing from files");
    }

    @Test
    void explainRelatedNamesTheWholeIndexZeroKindWithItsOwnSentence(@TempDir Path project) {
        // FR-015. The manifest publishes ZERO artifacts while the snapshot still holds the two endpoint
        // nodes — deliberately, and the ONLY way this branch is reachable at all: with a genuinely empty
        // graph both endpoints are missing and rule 5 (missing_endpoint) fires long before the empty-path
        // rule. That unreachability is exactly why the wrong sentence went unnoticed for the kind it was
        // written for while being emitted for the kind that does occur.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.wholeIndexZeroCensus(),
                Map.of(), CoverageServiceFixture.healthyLinkTypes());
        ProofTrace trace = new ExplainRelatedFormatter(service, null).formatTargetMode(
                ExplainRelatedRequest.of(CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(trace.whyNot()).isNotNull();
        assertThat(trace.whyNot().reason()).isEqualTo(WhyNot.ABSENCE_NOT_TRUSTWORTHY);
        assertThat(trace.whyNot().message())
                .as("the two kinds are different facts and must not share one sentence in EITHER "
                        + "direction — a build that emitted both would pass a one-directional pin")
                .contains(WHOLE_INDEX_ZERO_PHRASE)
                .doesNotContain(RECORDED_FAILURE_PHRASE);
    }

    @Test
    void explainRelatedCarriesTheCensusFigureItselfNotJustTheVerdict(@TempDir Path project) {
        // FR-033's second half. explain_related's diagnostics field is a List<String> of codes, so if the
        // figure is not in this message it is nowhere in the payload and the agent is told the answer is
        // unreliable without being told how much of the project was indexed.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());
        ProofTrace trace = new ExplainRelatedFormatter(service, null).formatTargetMode(
                ExplainRelatedRequest.of(CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(trace.whyNot().message())
                .contains("published 2 artifact(s)")
                .contains("2 of 2 file(s)");
        assertThat(trace.diagnostics())
                .as("the codes still ride the trace; the message is additive, not a replacement")
                .contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void aHealthyGenerationKeepsExplainRelatedsNoPathAnswerUntouched(@TempDir Path project) {
        // The negative control. A message rewrite that fired unconditionally would pass every cell above
        // while destroying the honest "no path within bounds" answer on every healthy project.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.healthyCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());
        ProofTrace trace = new ExplainRelatedFormatter(service, null).formatTargetMode(
                ExplainRelatedRequest.of(CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(trace.whyNot().reason()).isEqualTo(WhyNot.NO_PATH_WITHIN_BOUNDS);
        assertThat(trace.whyNot().message())
                .doesNotContain(RECORDED_FAILURE_PHRASE)
                .doesNotContain(WHOLE_INDEX_ZERO_PHRASE);
    }

    // ──────────────────── traverse: the surface whose only carrier was a bare code string (I2) ──

    @Test
    void traverseReplacesItsGraphClaimWithAnIndexClaimThatCarriesTheFigure(@TempDir Path project) {
        // Before this, traverse's why-not on an INVALID generation was the classifier's rule-4 fallback:
        // "No path was found ... within the searched depth/path bounds" — an assertion about the GRAPH,
        // on a generation whose own extractors contributed nothing. The code list carried
        // index.coverage_violation beside it, so the payload asserted absence and denied it at once.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());

        RetrievalService.TraverseResult result = service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(result.paths()).isEmpty();
        assertThat(result.whyNot()).isNotNull();
        assertThat(result.whyNot().code())
                .as("the wire value, pinned as the literal an agent filters on")
                .isEqualTo("absence_not_trustworthy")
                .isEqualTo(TraverseWhyNot.ABSENCE_NOT_TRUSTWORTHY)
                .isNotEqualTo(TraverseWhyNot.NO_PATH_WITHIN_BOUNDS);
        assertThat(result.whyNot().message())
                .contains("2 of 2 file(s)")
                .contains(RECORDED_FAILURE_PHRASE)
                .doesNotContain("No path was found");
    }

    @Test
    void aHealthyGenerationKeepsTraversesNoPathWithinBounds(@TempDir Path project) {
        // The negative control for the traverse arm, same argument as above.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.healthyCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());

        RetrievalService.TraverseResult result = service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(result.paths()).isEmpty();
        assertThat(result.whyNot().code()).isEqualTo(TraverseWhyNot.NO_PATH_WITHIN_BOUNDS);
    }

    @Test
    void aNonEmptyTraverseOnADemotedGenerationStillHasNoWhyNotAtAll(@TempDir Path project) {
        // Presence survives; only absence is suppressed (337's rule, restated for the message). A why-not
        // block on a walk that FOUND something would be the suppression over-firing into the answer.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, CoverageServiceFixture.demotingCensus(),
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());

        RetrievalService.TraverseResult result = service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.HEAD, CoverageServiceFixture.TAIL));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.whyNot()).isNull();
        assertThat(result.diagnostics()).contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void theCensusMissingShapeKeepsItsGraphAnswerBecauseItIsNotASuppressionCode(@TempDir Path project) {
        // The cell that separates the right fix from the cheap one, restated for the message layer.
        // index.census_missing DEMOTES but is deliberately outside 337's absence-unreliable set (FR-033
        // forbids widening the suppression), so it must NOT acquire the index-claim why-not — an
        // implementation that keyed the new arm on the demoter set would pass every other cell here.
        RetrievalService service = CoverageServiceFixture.serviceWith(project,
                CoverageCensus.CENSUS_SCHEMA_VERSION, null,
                CoverageServiceFixture.healthyKinds(), CoverageServiceFixture.healthyLinkTypes());

        RetrievalService.TraverseResult result = service.traverse(CoverageServiceFixture.walk(
                CoverageServiceFixture.TAIL, CoverageServiceFixture.HEAD));

        assertThat(service.status().freshness()).isEqualTo("INVALID");
        assertThat(result.diagnostics()).contains(IndexDiagnosticCodes.CENSUS_MISSING);
        assertThat(result.whyNot().code()).isEqualTo(TraverseWhyNot.NO_PATH_WITHIN_BOUNDS);
    }
}
