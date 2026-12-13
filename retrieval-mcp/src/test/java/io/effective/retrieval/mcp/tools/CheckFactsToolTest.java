package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.claims.ClaimBatchResult;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.ClaimVerdict;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.runtime.claims.CheckFactsService;
import io.effective.retrieval.core.runtime.claims.NotIndexedException;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T039a) — the MCP tool's OWN contract: the claim grammar it accepts and the payload it
 * emits.
 *
 * <p>Until now this class was covered only through {@code CheckFactsSurfaceParityTest}, which asserts
 * that MCP and CLI agree. Two surfaces can agree perfectly and both be wrong, so agreement is not a
 * substitute for a test of what either one says.
 *
 * <p><strong>Every rejection names the accepted values.</strong> That is the difference between a
 * closed vocabulary an agent can recover from and one it has to guess at: {@code "unknown predicate
 * 'writes-to'"} is a dead end, while the same message listing all seven tokens is a fix.
 */
class CheckFactsToolTest {

    // ===== the claim grammar (RC-003) =====

    @Test
    void aClaimsValueThatIsNotAnArrayIsRejectedByShape() {
        assertThatThrownBy(() -> CheckFactsTool.parseClaims("has-kind app.Svc java.class"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'claims' must be an array of claim objects");
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be an array");
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(List.of("not-an-object")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("each claim must be an object");
    }

    @Test
    void anUnknownPredicateIsRejectedNamingEveryAcceptedToken() {
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(List.of(
                claimMap("writes-to", "app.Svc"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown predicate 'writes-to'")
                .satisfies(e -> {
                    for (ClaimPredicate p : ClaimPredicate.values()) {
                        assertThat(e.getMessage())
                                .describedAs("a closed vocabulary must SAY what it accepts")
                                .contains(p.token());
                    }
                });
    }

    @Test
    void aSubjectWithoutARefIsRejectedNamingTheField() {
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(List.of(
                Map.of("predicate", "has-kind", "subject", Map.of("kind", "java.class")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'subject' must be an object with a 'ref'");
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(List.of(
                Map.of("predicate", "has-kind", "subject", "app.Svc"))))
                .describedAs("a bare string is the most likely mistake and must not be silently accepted")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'subject' must be an object with a 'ref'");
    }

    @Test
    void anObjectWithoutARefIsRejectedNamingTheObjectNotTheSubject() {
        Map<String, Object> claim = claimMap("links", "app.Svc");
        claim.put("edgeType", "writes");
        claim.put("object", Map.of("kind", "db.table"));
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(List.of(claim)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'object' must be an object with a 'ref'");
    }

    @Test
    void aWellFormedClaimParsesEveryFieldItWasGiven() {
        Map<String, Object> claim = claimMap("reaches", "app.Svc");
        claim.put("object", Map.of("ref", "public.visit", "kind", "db.table"));
        claim.put("edgeTypes", List.of("calls", "writes"));
        claim.put("maxHops", 3);

        List<FactClaim> parsed = CheckFactsTool.parseClaims(List.of(claim));
        assertThat(parsed).hasSize(1);
        FactClaim c = parsed.get(0);
        assertThat(c.predicate()).isEqualTo(ClaimPredicate.REACHES);
        assertThat(c.subject().ref()).isEqualTo("app.Svc");
        assertThat(c.object().ref()).isEqualTo("public.visit");
        assertThat(c.object().kind()).isEqualTo("db.table");
        assertThat(c.edgeTypes()).containsExactly("calls", "writes");
        assertThat(c.effectiveMaxHops()).isEqualTo(3);
    }

    @Test
    void anAbsentMaxHopsTakesTheDefaultButAnOpaqueOneIsMalformed() {
        Map<String, Object> claim = claimMap("reaches", "app.Svc");
        claim.put("object", Map.of("ref", "public.visit"));
        assertThat(CheckFactsTool.parseClaims(List.of(claim)).get(0).effectiveMaxHops())
                .describedAs("an OMITTED optional field takes the declared default")
                .isEqualTo(FactClaim.DEFAULT_MAX_HOPS);

        // Corrected after the diff gate: a PRESENT but opaque value silently becoming the default is
        // the same defect FR-008 bans for the clamp -- answering a 5-hop question when the caller
        // wrote something else and reporting the answer as if it were theirs. Omitting the field and
        // mis-typing it are different acts. There is no JSON-Schema validator on the MCP dispatch
        // path, so this parse is the only place the distinction can be drawn.
        claim.put("maxHops", "three");
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(List.of(claim)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'maxHops' must be an integer")
                .hasMessageContaining("never silently defaulted");

        claim.put("maxHops", 2.5);
        assertThatThrownBy(() -> CheckFactsTool.parseClaims(List.of(claim)))
                .describedAs("a non-integral number is opaque too — 2.5 hops is not a hop bound")
                .isInstanceOf(IllegalArgumentException.class);

        claim.put("maxHops", 3);
        assertThat(CheckFactsTool.parseClaims(List.of(claim)).get(0).effectiveMaxHops()).isEqualTo(3);
    }

    @Test
    void claimOrderAndDuplicatesArePreserved() {
        List<FactClaim> parsed = CheckFactsTool.parseClaims(List.of(
                claimMap("has-kind", "a"), claimMap("has-kind", "b"), claimMap("has-kind", "a")));
        assertThat(parsed).extracting(c -> c.subject().ref())
                .describedAs("results are positional; reordering or deduping would misalign every row")
                .containsExactly("a", "b", "a");
    }

    // ===== the emitted payload =====

    @Test
    void aPostureIsPresentOnlyOnTheVerdictThatCarriesOne() {
        Map<String, Object> negative = firstResult(batchOf(
                result(ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.OPEN)));
        assertThat(negative).containsEntry("posture", "open");

        Map<String, Object> positive = firstResult(batchOf(result(ClaimVerdict.CONFIRMED, null)));
        assertThat(positive)
                .describedAs("an absent key, not a null one: a reader must not have to distinguish "
                        + "'no posture' from 'posture unknown'")
                .doesNotContainKey("posture");
    }

    @Test
    void theRollupCarriesAllSixTokensIncludingZeros() {
        Map<String, Object> payload = CheckFactsTool.toPayload(
                batchOf(result(ClaimVerdict.CONFIRMED, null)));
        @SuppressWarnings("unchecked")
        Map<String, Object> rollup = (Map<String, Object>) payload.get("rollup");
        for (ClaimVerdict v : ClaimVerdict.values()) {
            assertThat(rollup)
                    .describedAs("a caller must never distinguish 'zero refutations' from 'key missing'")
                    .containsKey(v.token());
        }
        assertThat(rollup).containsEntry("confirmed", 1).containsEntry("refuted", 0);
    }

    @Test
    void theTwoEvidenceShapesSerializeDifferentlyAndNeitherLeaksNullFields() {
        Map<String, Object> structural = firstEvidence(batchOf(
                result(ClaimVerdict.NOT_IN_GRAPH, NegativeClaimPosture.CLOSED)));
        assertThat(structural).containsEntry("structural", true).containsKey("detail")
                .doesNotContainKeys("sourcePath", "lineStart", "lineEnd");

        Map<String, Object> located = firstEvidence(batchOf(new ClaimResult(claim(),
                ClaimVerdict.CONFIRMED, null, List.of(),
                List.of(ClaimEvidence.source("java-source", "src/Svc.java", 4, 9)), "ok",
                resolvedSubject(), null)));
        assertThat(located).containsEntry("structural", false)
                .containsEntry("sourcePath", "src/Svc.java")
                .containsEntry("lineStart", 4).containsEntry("lineEnd", 9)
                .doesNotContainKey("detail");
    }

    @Test
    void theEmptyIndexDiagnosticIsRewrittenIntoSomethingAReaderCanAct0n() {
        ClaimBatchResult batch = new ClaimBatchResult(List.of(), Map.of(), 0, 1, "FRESH", "g",
                List.of(CheckFactsService.EMPTY_INDEX_CODE), null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics =
                (List<Map<String, Object>>) CheckFactsTool.toPayload(batch).get("diagnostics");

        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0)).containsEntry("code", CheckFactsService.EMPTY_INDEX_CODE)
                .containsEntry("severity", "warning");
        assertThat((String) diagnostics.get(0).get("message"))
                .describedAs("the message must say the results describe the INDEX, or a wall of honest "
                        + "not-founds reads as a verdict on the caller's claims")
                .contains("describe the index, not your claims");
    }

    @Test
    void anUnrecognizedDiagnosticCodeStillCarriesAMessageRatherThanNull() {
        ClaimBatchResult batch = new ClaimBatchResult(List.of(), Map.of(), 0, 1, "FRESH", "g",
                List.of("check_facts.something_new"), null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics =
                (List<Map<String, Object>>) CheckFactsTool.toPayload(batch).get("diagnostics");
        assertThat(diagnostics.get(0).get("message")).isEqualTo("check_facts.something_new");
    }

    @Test
    void theEnvelopeAlwaysCarriesTheCaveatAndTheFreshnessItWasAnsweredFrom() {
        Map<String, Object> payload = CheckFactsTool.toPayload(
                new ClaimBatchResult(List.of(), Map.of(), 4, 1, "STALE", "gen-9", List.of(), null));
        assertThat(payload).containsEntry("freshness", "STALE")
                .containsEntry("generationId", "gen-9")
                .containsEntry("omittedCount", 4)
                .containsEntry("vocabularyVersion", 1);
        assertThat((String) payload.get("caveat"))
                .isEqualTo(ClaimBatchResult.MANDATORY_CAVEAT);
    }

    @Test
    void theSubjectDisclosureSurvivesOntoTheWire() {
        Map<String, Object> first = firstResult(batchOf(result(ClaimVerdict.CONFIRMED, null)));
        @SuppressWarnings("unchecked")
        Map<String, Object> subject = (Map<String, Object>) first.get("subject");
        assertThat(subject).containsEntry("ref", "app.Svc")
                .containsEntry("resolution", "AMBIGUOUS")
                .containsEntry("candidatesTotal", 3)
                .containsEntry("resolvedId", "java.class:svc");
    }

    // ===== handle(): the error envelopes an MCP client actually parses =====

    @Test
    void aMalformedClaimIsAnErrorEnvelopeAndTheServiceIsNeverCalled() {
        // The grammar is checked BEFORE the graph is touched. If a bad predicate reached the service
        // the caller would get an index-shaped failure for an input-shaped mistake.
        StubFacade facade = new StubFacade(batchOf(result(ClaimVerdict.CONFIRMED, null)));
        Map<String, Object> out = new CheckFactsTool(facade)
                .handle(Map.of("claims", List.of(claimMap("writes-to", "app.Svc"))));

        assertErrorEnvelope(out, "check_facts.malformed_claim");
        assertThat(facade.called)
                .describedAs("validation must not cost a graph walk")
                .isFalse();
    }

    @Test
    void anAbsentClaimsKeyIsAMalformedClaimRatherThanAnEmptySuccess() {
        // Answering an empty batch here would report "0 refutations" for a call that asked nothing —
        // green, and meaningless.
        Map<String, Object> out = new CheckFactsTool(new StubFacade(batchOf()))
                .handle(Map.of());
        assertErrorEnvelope(out, "check_facts.malformed_claim");
    }

    @Test
    void aNullInputMapIsHandledRatherThanThrown() {
        assertErrorEnvelope(new CheckFactsTool(new StubFacade(batchOf())).handle(null),
                "check_facts.malformed_claim");
    }

    @Test
    void anUnloadedIndexIsTheNotIndexedErrorNeverABatchOfNegatives() {
        StubFacade facade = new StubFacade(new NotIndexedException());
        Map<String, Object> out = new CheckFactsTool(facade)
                .handle(Map.of("claims", List.of(claimMap("has-kind", "app.Svc"))));

        assertErrorEnvelope(out, NotIndexedException.CODE);
        assertThat(out)
                .describedAs("an error envelope carries no results — fifty honest negatives for a "
                        + "batch that could not be evaluated is a lie of composition")
                .doesNotContainKey("results");
    }

    @Test
    void anOverCapBatchIsRejectedAsMalformedRatherThanSilentlyTruncated() {
        StubFacade facade = new StubFacade(
                new IllegalArgumentException("at most 500 claims may be submitted (was 501)"));
        Map<String, Object> out = new CheckFactsTool(facade)
                .handle(Map.of("claims", List.of(claimMap("has-kind", "app.Svc"))));
        assertErrorEnvelope(out, "check_facts.malformed_claim");
    }

    @Test
    void aWellFormedCallReturnsTheSuccessPayloadNotAnErrorEnvelope() {
        Map<String, Object> out = new CheckFactsTool(
                new StubFacade(batchOf(result(ClaimVerdict.CONFIRMED, null))))
                .handle(Map.of("claims", List.of(claimMap("has-kind", "app.Svc"))));

        assertThat(out).doesNotContainKey("status").containsKeys("results", "rollup", "caveat");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) out.get("results");
        assertThat(results).hasSize(1);
        assertThat(results.get(0)).containsEntry("verdict", "confirmed");
    }

    private static void assertErrorEnvelope(Map<String, Object> out, String expectedCode) {
        assertThat(out).containsEntry("status", "error");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) out.get("diagnostics");
        assertThat(diagnostics).hasSize(1);
        assertThat(diagnostics.get(0)).containsEntry("code", expectedCode)
                .containsEntry("severity", "error");
        assertThat((String) diagnostics.get(0).get("message"))
                .describedAs("an error code without a message makes the caller guess the fix")
                .isNotBlank();
    }

    /** Minimal facade stub: this suite tests the TOOL, so the service behind it is a fixture. */
    private static final class StubFacade extends McpRetrievalFacade {
        private final ClaimBatchResult batch;
        private final RuntimeException failure;
        private boolean called;

        StubFacade(ClaimBatchResult batch) {
            super(new io.effective.retrieval.core.runtime.service.RetrievalService());
            this.batch = batch;
            this.failure = null;
        }

        StubFacade(RuntimeException failure) {
            super(new io.effective.retrieval.core.runtime.service.RetrievalService());
            this.batch = null;
            this.failure = failure;
        }

        @Override
        public ClaimBatchResult checkFacts(List<FactClaim> claims) {
            called = true;
            if (failure != null) {
                throw failure;
            }
            return batch;
        }
    }

    // ===== the descriptor =====

    @Test
    void theDescriptorPinsTheResponseCeilingAndItsDocumentation() {
        assertThat(CheckFactsTool.documentationRefs())
                .describedAs("the bounded-response doc is not optional: the tool truncates")
                .containsExactly("check-facts", "mcp-bounded-response");
    }

    // ===== fixtures =====

    private static Map<String, Object> claimMap(String predicate, String subjectRef) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("predicate", predicate);
        m.put("subject", Map.of("ref", subjectRef));
        m.put("kind", "java.class");
        return m;
    }

    private static FactClaim claim() {
        return new FactClaim(ClaimPredicate.HAS_KIND, ClaimReference.of("app.Svc"), null, null,
                List.of(), "java.class", null, null);
    }

    private static ClaimReference resolvedSubject() {
        return ClaimReference.of("app.Svc")
                .resolvedAs(ClaimReference.Resolution.AMBIGUOUS, 3, "java.class:svc");
    }

    private static ClaimResult result(ClaimVerdict verdict, NegativeClaimPosture posture) {
        return new ClaimResult(claim(), verdict, posture, List.of("w"),
                List.of(ClaimEvidence.structural("no source line")), "because", resolvedSubject(), null);
    }

    private static ClaimBatchResult batchOf(ClaimResult... results) {
        List<ClaimResult> list = List.of(results);
        return new ClaimBatchResult(list, ClaimBatchResult.rollupOf(list), 0, 1, "FRESH", "g",
                List.of(), null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstResult(ClaimBatchResult batch) {
        return ((List<Map<String, Object>>) CheckFactsTool.toPayload(batch).get("results")).get(0);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstEvidence(ClaimBatchResult batch) {
        return ((List<Map<String, Object>>) firstResult(batch).get("evidence")).get(0);
    }
}
