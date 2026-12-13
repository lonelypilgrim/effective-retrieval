package io.effective.retrieval.cli.commands;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.claims.WitnessHop;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a) — the CLI rendering contract and the exit code.
 *
 * <p>These are not cosmetics. The text form is what a human reads when they run the verification
 * phase by hand, and it is where an over-trusted negative does its damage: a bare
 * {@code not-in-graph} line invites the reader to conclude the program does not do the thing, when
 * on an open posture it means only that nothing extracted it. So the renderer is required to SPELL
 * OUT what an open negative licenses rather than emit a token and leave the inference to the reader.
 */
class CheckFactsCommandTest {

    private final CheckFactsCommand command = new CheckFactsCommand(false);

    // ===== the exit code =====

    @Test
    void aBatchContainingRefutationsStillExitsZeroByDefault() {
        ClaimBatchResult refuting = batch(result(ClaimVerdict.REFUTED, null));
        assertThat(refuting.hasRefutation()).isTrue();
        assertThat(new CheckFactsCommand(false).exitCode(refuting))
                .describedAs("the verdicts are the output, not the process result — a verification "
                        + "phase that failed the build by default would be adopted by nobody, which is "
                        + "this feature's own top-listed risk")
                .isZero();
    }

    @Test
    void failOnRefutedIsTheOptInForCiAndFiresOnlyOnARefutation() {
        assertThat(new CheckFactsCommand(true).exitCode(batch(result(ClaimVerdict.REFUTED, null))))
                .isEqualTo(1);
        assertThat(new CheckFactsCommand(true).exitCode(batch(result(ClaimVerdict.CONFIRMED, null))))
                .isZero();
        assertThat(new CheckFactsCommand(true).exitCode(
                batch(result(ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.OPEN))))
                .describedAs("an absence is not a contradiction; failing on it would fail on every "
                        + "open-posture relation in the graph")
                .isZero();
        assertThat(new CheckFactsCommand(true).exitCode(
                batch(result(ClaimVerdict.SUBJECT_NOT_FOUND, null))))
                .describedAs("naming something absent from the index is a claim about the index")
                .isZero();
    }

    // ===== rendering =====

    @Test
    void anOpenNegativePrintsWhatItDoesNotMeanRatherThanJustAToken() {
        String out = command.render(batch(new ClaimResult(linksClaim(), ClaimVerdict.NOT_IN_GRAPH,
                NegativeClaimPosture.OPEN, List.of(),
                List.of(ClaimEvidence.structural("no matching link; an absence has no witness")),
                "no 'writes' link found; this relation does not claim completeness, so absence "
                        + "licenses nothing", resolved(), object())));

        assertThat(out).contains("not-in-graph").contains("posture=open");
        assertThat(out)
                .describedAs("the reader must not have to know what 'open' means to read the line")
                .contains("absence licenses nothing");
    }

    @Test
    void aClosedNegativePrintsThatAbsenceMeansAbsence() {
        String out = command.render(batch(new ClaimResult(linksClaim(), ClaimVerdict.NOT_IN_GRAPH,
                NegativeClaimPosture.CLOSED, List.of(),
                List.of(ClaimEvidence.structural("no matching link")),
                "no 'declares' link found; this relation is declared complete, so absence means absence",
                resolved(), object())));
        assertThat(out).contains("posture=closed").contains("absence means absence");
    }

    @Test
    void everyVerdictPrintsAnEvidenceLineAndANegativeNeverPrintsABlankOne() {
        String out = command.render(batch(
                result(ClaimVerdict.CONFIRMED, null),
                result(ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.OPEN),
                result(ClaimVerdict.SUBJECT_NOT_FOUND, null)));
        assertThat(out.lines().filter(l -> l.contains("(no source line)")).count())
                .describedAs("a structural marker prints as a marker, never as an empty indent")
                .isEqualTo(3);
    }

    @Test
    void aSourceLocationPrintsAsPathAndRange() {
        String out = command.render(batch(new ClaimResult(claim(), ClaimVerdict.CONFIRMED, null,
                List.of(), List.of(ClaimEvidence.source("java-source", "src/Svc.java", 12, 18)),
                "ok", resolved(), null)));
        assertThat(out).contains("src/Svc.java:12-18");
    }

    @Test
    void anAmbiguousSubjectDisclosesTheCountAndWhichCandidateMatched() {
        // The whole safety argument for existential evaluation is that the ambiguity is DISCLOSED.
        // If the CLI drops it, the argument does not hold on this surface.
        String out = command.render(batch(new ClaimResult(claim(), ClaimVerdict.CONFIRMED, null,
                List.of(), List.of(ClaimEvidence.structural("m")), "ok",
                ClaimReference.of("Visit").resolvedAs(ClaimReference.Resolution.AMBIGUOUS, 4,
                        "java.class:visit"), null)));
        assertThat(out).contains("ambiguous: 4 candidates; matched java.class:visit");
    }

    @Test
    void anUnambiguousSubjectPrintsNoAmbiguityLine() {
        assertThat(command.render(batch(result(ClaimVerdict.CONFIRMED, null))))
                .doesNotContain("ambiguous:");
    }

    @Test
    void theRollupPrintsAllSixCountersIncludingZeros() {
        String out = command.render(batch(result(ClaimVerdict.CONFIRMED, null)));
        for (ClaimVerdict v : ClaimVerdict.values()) {
            assertThat(out)
                    .describedAs("%s must be readable as zero, not as absent", v.token())
                    .contains(v.token() + "=");
        }
        assertThat(out).contains("confirmed=1").contains("refuted=0").contains("(omitted 0)");
    }

    @Test
    void theCaveatAndTheFreshnessPrintOncePerRun() {
        String out = command.render(batch(
                result(ClaimVerdict.CONFIRMED, null), result(ClaimVerdict.REFUTED, null)));
        assertThat(out.lines().filter(l -> l.contains("Structural assertions checked")).count())
                .describedAs("once per run, not once per claim — repeating it trains the reader to "
                        + "skip it")
                .isEqualTo(1);
        assertThat(out).contains("freshness: FRESH").contains("generationId: gen-1");
    }

    @Test
    void batchDiagnosticsArePrintedRatherThanSwallowed() {
        ClaimBatchResult withDiagnostic = new ClaimBatchResult(List.of(), Map.of(), 0, 1, "FRESH",
                "gen-1", List.of("check_facts.empty_index"), null);
        assertThat(command.render(withDiagnostic)).contains("diagnostic: check_facts.empty_index");
    }

    @Test
    void theSubjectLineShowsTheRelationAndObjectForATwoEndpointClaim() {
        String out = command.render(batch(new ClaimResult(linksClaim(), ClaimVerdict.CONFIRMED, null,
                List.of(), List.of(ClaimEvidence.structural("m")), "ok", resolved(), object())));
        assertThat(out).contains("app.Svc -writes-> public.visit");
    }

    @Test
    void theSubjectLineShowsTheAssertedKindForAKindClaim() {
        assertThat(command.render(batch(result(ClaimVerdict.CONFIRMED, null))))
                .contains("app.Svc : java.class");
    }

    @Test
    void anEmptyBatchStillPrintsTheRollupAndTheCaveat() {
        // The degenerate case a caller hits when every claim was omitted or the input was empty. A
        // silent run reads as success.
        String out = command.render(new ClaimBatchResult(List.of(), Map.of(), 0, 1, "FRESH", "gen-1",
                List.of(), null));
        assertThat(out).contains("rollup:").contains("Structural assertions checked");
    }

    // ===== feature 496 (T023; contracts/check-facts-v2.md "CLI text") =====

    private static final String NL = System.lineSeparator();

    private static FactClaim reachesClaim() {
        return new FactClaim(ClaimPredicate.REACHES, ClaimReference.of("app.Svc"), ClaimReference.of("public.visit"),
                null, List.of(), null, null, null);
    }

    @Test
    void aConfirmedReachPrintsItsPathAndOneEvidenceLinePerHopAfterTheAmbiguityLine() {
        ClaimResult r = new ClaimResult(reachesClaim(), ClaimVerdict.CONFIRMED, null, List.of("db.table:visit"),
                List.of(ClaimEvidence.source("jdbc", "src/Dao.java", 40, 41)), "reached at depth 2 via writes",
                ClaimReference.of("app.Svc").resolvedAs(ClaimReference.Resolution.AMBIGUOUS, 2, "java.class:svc"),
                object()).withWitnessPath(List.of(
                new WitnessHop("java.class:svc", "java.method:dao", "calls",
                        ClaimEvidence.source("java-source", "src/Svc.java", 88, 88)),
                new WitnessHop("java.method:dao", "db.table:visit", "writes",
                        ClaimEvidence.structural("link carries no source location"))));
        assertThat(command.render(batch(r))).startsWith(
                "confirmed          reaches          app.Svc public.visit" + NL
                        + "  reached at depth 2 via writes" + NL
                        + "    src/Dao.java:40-41" + NL
                        + "    ambiguous: 2 candidates; matched java.class:svc" + NL
                        + "    path: java.class:svc -calls-> java.method:dao -writes-> db.table:visit" + NL
                        + "      src/Svc.java:88-88" + NL
                        + "      (no source line) link carries no source location" + NL
                        + "rollup:");
    }

    @Test
    void aSelfReachPrintsItsDepthRatherThanAnEmptyPath() {
        ClaimReference echo = ClaimReference.of("app.Svc").resolvedAs(ClaimReference.Resolution.EXACT, 1,
                "java.class:svc");
        ClaimResult r = new ClaimResult(reachesClaim(), ClaimVerdict.CONFIRMED, null, List.of("java.class:svc"),
                List.of(ClaimEvidence.structural("self-reach")),
                "subject and object are the same artifact: reached at depth 0", echo, echo)
                .withWitnessPath(List.of());
        assertThat(command.render(batch(r))).contains(
                "    (no source line) self-reach" + NL + "    path: (self-reach, depth 0)" + NL + "rollup:");
    }

    @Test
    void aNotFoundPrintsOneNearestLinePerCandidateAndANullKindPrintsOnlyTheDistance() {
        ClaimResult r = new ClaimResult(claim(), ClaimVerdict.SUBJECT_NOT_FOUND, null, List.of(),
                List.of(ClaimEvidence.structural("subject 'app.Svx' is absent from the index")),
                "subject 'app.Svx' is absent from the index",
                ClaimReference.of("app.Svx").resolvedAs(ClaimReference.Resolution.UNRESOLVED, 0, null), null)
                .withCandidates(List.of(new ClaimCandidate("java.class:svc", "app.Svc", "java.class", 1),
                        new ClaimCandidate("x:svd", null, null, 2)));
        assertThat(command.render(batch(r))).startsWith(
                "subject-not-found  has-kind         app.Svx : java.class" + NL
                        + "  subject 'app.Svx' is absent from the index" + NL
                        + "    (no source line) subject 'app.Svx' is absent from the index" + NL
                        + "    nearest: app.Svc (java.class, distance 1)" + NL
                        + "    nearest: x:svd (distance 2)" + NL
                        + "rollup:");
    }

    @Test
    void aResultWithNeitherKeyPrintsNoPathOrNearestLine() {
        String out = command.render(batch(result(ClaimVerdict.CONFIRMED, null), result(ClaimVerdict.SUBJECT_NOT_FOUND,
                null)));
        assertThat(out).doesNotContain("path:").doesNotContain("nearest:");
    }

    // ===== fixtures =====

    private static FactClaim claim() {
        return new FactClaim(ClaimPredicate.HAS_KIND, ClaimReference.of("app.Svc"), null, null,
                List.of(), "java.class", null, null);
    }

    private static FactClaim linksClaim() {
        return new FactClaim(ClaimPredicate.LINKS, ClaimReference.of("app.Svc"),
                ClaimReference.of("public.visit"), "writes", List.of(), null, null, null);
    }

    private static ClaimReference resolved() {
        return ClaimReference.of("app.Svc")
                .resolvedAs(ClaimReference.Resolution.EXACT, 1, "java.class:svc");
    }

    private static ClaimReference object() {
        return ClaimReference.of("public.visit")
                .resolvedAs(ClaimReference.Resolution.EXACT, 1, "db.table:visit");
    }

    private static ClaimResult result(ClaimVerdict verdict, NegativeClaimPosture posture) {
        return new ClaimResult(claim(), verdict, posture, List.of(),
                List.of(ClaimEvidence.structural("no single source line")), "because", resolved(), null);
    }

    private static ClaimBatchResult batch(ClaimResult... results) {
        List<ClaimResult> list = List.of(results);
        return new ClaimBatchResult(list, ClaimBatchResult.rollupOf(list), 0, 1, "FRESH", "gen-1",
                List.of(), null);
    }
}
