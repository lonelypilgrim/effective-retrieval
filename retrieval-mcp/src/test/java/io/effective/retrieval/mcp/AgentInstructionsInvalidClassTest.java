package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.CensusSummary;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 345 (T058, FR-027) — the connect-time block gets a DEDICATED class for {@code INVALID}.
 *
 * <p>{@code UNRECOGNIZED} already catches it, and that is the safety floor rather than the deliverable:
 * it renders "reports an unrecognized index freshness, so this server cannot vouch for it", which is
 * false — this server knows exactly what is wrong and by how much. The dedicated class says the cause
 * and the census figure.
 *
 * <h2>Where the figure comes from, and why it matters</h2>
 *
 * <p>From the census summary, NOT from {@code validationSummary}. {@code status()} passes {@code null}
 * for {@code validationSummary} on routine polls — the poll on which the connect block is rendered — so
 * a class reading it would publish a block with no figure at all. Worse, {@code classify} reaches
 * {@code validationSummary} only after the {@code summary == null → COUNT_UNKNOWN} test, so an
 * {@code INVALID} check placed there would never run.
 */
class AgentInstructionsInvalidClassTest {

    private static final String ROOT = "/srv/projects/demo";

    private static CensusSummary census(int numerator, int denominator) {
        return new CensusSummary(denominator + 1, numerator, denominator, 0, 1, false, false,
                List.of(new CensusSummary.ExtensionCount(".java", denominator)), null,
                List.of(new CensusSummary.ExtractorRow("java-source", denominator, numerator,
                        "COMPLETED", "matched-nonzero")),
                null, List.of(), null, null);
    }

    private static RetrievalStatus invalidStatus(IndexingValidationSummary summary) {
        return new RetrievalStatus("gen-1", "gen-1", "INVALID", List.of(), "SUCCEEDED", ROOT, "job-1",
                Instant.parse("2026-08-16T00:00:00Z"), Instant.parse("2026-08-16T00:00:01Z"),
                Instant.parse("2026-08-16T00:00:02Z"), 0, 5L, summary,
                Completeness.of(0, 262, false), census(0, 262));
    }

    @Test
    void anInvalidAggregateGetsItsOwnClassRatherThanFallingThroughToUnrecognized() {
        assertThat(AgentInstructions.classify(invalidStatus(null)))
                .isEqualTo(AgentInstructions.StateClass.INVALID_COVERAGE);
    }

    @Test
    void theClassIsEvaluatedAboveTheCountUnknownGateSoARoutinePollStillReachesIt() {
        // The load-bearing ordering. On a routine poll validationSummary is null, and COUNT_UNKNOWN is
        // returned the moment classify reaches it — so an INVALID check placed after that line is dead
        // code that every real poll walks straight past.
        assertThat(AgentInstructions.classify(invalidStatus(null)))
                .isEqualTo(AgentInstructions.StateClass.INVALID_COVERAGE);
        assertThat(AgentInstructions.classify(invalidStatus(summary(0))))
                .isEqualTo(AgentInstructions.StateClass.INVALID_COVERAGE);
    }

    @Test
    void theRenderedBlockNamesTheCauseAndTheCensusFigure() {
        String text = AgentInstructions.stateText(invalidStatus(null));

        assertThat(text).contains(ROOT);
        // The figure an operator can act on: how much of what the run SAW it turned into artifacts.
        // Asserted as the RENDERED PHRASE rather than as two loose substrings — "0" and "262" both
        // appear in a block that says nothing about coverage at all.
        assertThat(text).contains("0 of 262");
        assertThat(text).doesNotContain("unrecognized index freshness");
    }

    /**
     * Feature 345 (diff-gate Important 1, FR-037) — an {@code INVALID} generation whose census is
     * MISSING has no measured ratio, and the block must not invent one.
     *
     * <p>{@code Completeness.unknown()} publishes {@code numerator} and {@code denominator} as
     * {@code 0} (they are absent information, and omitting them would read as "fine"), so a renderer
     * that formats the two scalars unconditionally prints <i>"produced artifacts from 0 of 0 file(s)
     * an active extractor's declared file types matched"</i> — a measurement that was never taken,
     * attributed to a cause (FR-014/FR-015 under-coverage) that is not the one that fired. The block
     * correctly stays NOT READY / REFUSE either way; the figure and the cause were wrong.
     */
    @Test
    void anInvalidGenerationWhoseCensusIsMissingNeverPublishesAMeasuredRatio() {
        String text = AgentInstructions.stateText(censusMissingStatus());

        // The fabricated measurement, named exactly. `0 of 0` is the only rendering the old code could
        // produce here, so its absence is the observable this cell exists for.
        assertThat(text).doesNotContain("0 of 0");
        // ... and the honest replacement: the axis is UNKNOWN, and the cause is named by its stable code.
        assertThat(text).contains(Completeness.UNKNOWN);
        assertThat(text).contains(IndexDiagnosticCodes.CENSUS_MISSING);
        // The cause is a missing evidence base, NOT the FR-014/FR-015 under-coverage verdict.
        assertThat(text).doesNotContain("COVERAGE VIOLATION");
        // Unchanged by the fix: SC-001 holds in both shapes.
        assertThat(text).contains(AgentInstructions.NOT_READY).contains(AgentInstructions.REFUSE);
        assertThat(text).contains(AgentInstructions.REMEDIATION_FORCE);
        assertThat(text).doesNotContain("unrecognized index freshness");
    }

    /**
     * The one-variable control. Only the completeness group and the diagnostic differ from the cell
     * above, so a renderer that answered "UNKNOWN" for every {@code INVALID} generation would delete
     * the census figure FR-033 requires and fail here.
     */
    @Test
    void aMeasuredInvalidGenerationStillPublishesItsCensusFigureAndNamesTheViolation() {
        String text = AgentInstructions.stateText(invalidStatus(null));

        assertThat(text).contains("0 of 262");
        assertThat(text).contains("COVERAGE VIOLATION");
        assertThat(text).doesNotContain(IndexDiagnosticCodes.CENSUS_MISSING);
    }

    /**
     * The FR-037 shape as the serve-time overlay builds it: aggregate {@code INVALID}, completeness
     * {@code UNKNOWN}, census summary {@code null}, and exactly the {@code index.census_missing} ERROR
     * ({@code CoverageVerdictEvaluator.evaluate}, marker present + census absent).
     */
    private static RetrievalStatus censusMissingStatus() {
        Diagnostic censusMissing = new Diagnostic(IndexDiagnosticCodes.CENSUS_MISSING,
                DiagnosticSeverity.ERROR,
                "This generation is marked as carrying a coverage census, but the census is absent or "
                        + "bound to another generation.",
                List.of(), null, List.of(),
                "Re-index the project (index --force) to rebuild the generation and its census.",
                "gen-1", "core-runtime", Map.of());
        return new RetrievalStatus("gen-1", "gen-1", "INVALID", List.of(censusMissing), "SUCCEEDED", ROOT,
                "job-1", Instant.parse("2026-08-16T00:00:00Z"), Instant.parse("2026-08-16T00:00:01Z"),
                Instant.parse("2026-08-16T00:00:02Z"), 0, 5L, null, Completeness.unknown(), null);
    }

    @Test
    void genuinelyUnknownAggregatesStillReachUnrecognized() {
        // The one-variable control. Adding a class for INVALID must not turn the fail-closed default
        // into a permissive one: a freshness value this server has never heard of still reports NOT
        // READY through UNRECOGNIZED.
        RetrievalStatus mystery = new RetrievalStatus("gen-1", "gen-1", "SOMETHING_NEW", List.of(),
                "SUCCEEDED", ROOT, "job-1", null, null, null, 0, 5L, null,
                Completeness.unknown(), null);

        assertThat(AgentInstructions.classify(mystery))
                .isEqualTo(AgentInstructions.StateClass.UNRECOGNIZED);
    }

    @Test
    void countUnknownAndZeroArtifactsKeepTheirPresentMeanings() {
        // FR-029: this feature adds a class, it does not repurpose the two feature-316 ones.
        assertThat(AgentInstructions.classify(new RetrievalStatus("gen-1", "gen-1", "FRESH", List.of(),
                "SUCCEEDED", ROOT, "job-1", null, null, null, 0, 5L, null,
                Completeness.of(2, 5, false), census(2, 5))))
                .isEqualTo(AgentInstructions.StateClass.COUNT_UNKNOWN);
        assertThat(AgentInstructions.classify(new RetrievalStatus("gen-1", "gen-1", "FRESH", List.of(),
                "SUCCEEDED", ROOT, "job-1", null, null, null, 0, 5L, summary(0),
                Completeness.of(2, 5, false), census(2, 5))))
                .isEqualTo(AgentInstructions.StateClass.ZERO_ARTIFACTS);
    }

    @Test
    void anInFlightJobStillWinsOverTheNewClass() {
        // Precedence, not vocabulary: a RUNNING job has not finished measuring coverage, so IN_PROGRESS
        // must stay ahead of a class that reports a coverage verdict.
        RetrievalStatus running = new RetrievalStatus("gen-1", "gen-1", "INVALID", List.of(), "RUNNING",
                ROOT, "job-1", null, null, null, 0, 5L, null, Completeness.unknown(), null);

        assertThat(AgentInstructions.classify(running))
                .isEqualTo(AgentInstructions.StateClass.IN_PROGRESS);
    }

    private static IndexingValidationSummary summary(int artifactCount) {
        return new IndexingValidationSummary("gen-1", "gen-1", "gen-1", GenerationFreshnessState.CURRENT,
                10L, List.of("java-source"), artifactCount, Map.of(), 0, 0, Map.of(), Map.of(),
                List.of(), Map.of(), false,
                new IndexingValidationSummary.Truncation(1, 0, 0, 0, "none"), List.of());
    }
}
