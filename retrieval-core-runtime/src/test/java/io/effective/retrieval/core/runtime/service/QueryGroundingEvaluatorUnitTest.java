package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 369 (T014) — the C-B predicate's cells, <strong>index-free</strong> against a hand-built
 * vocabulary. Every assertion is an exact value or an exact relation; nothing here is a presence
 * check ("the field is written" is close to vacuous when an empty list is the defect being avoided).
 */
class QueryGroundingEvaluatorUnitTest {

    private final QueryGroundingEvaluator evaluator =
            new QueryGroundingEvaluator(QueryGroundingFixtures.vocabulary());

    @Test
    void theSplitIsThePRODUCTIONCallsOutputInLinkedHashSetOrder() {
        List<String> production =
                new ArrayList<>(new Bm25SuppressionPolicy().distinctiveQueryTokens("PatientServiceImpl"));

        assertThat(evaluator.distinctiveTokens("PatientServiceImpl"))
                .containsExactlyElementsOf(production);
        assertThat(production).containsExactly("patientserviceimpl", "patient", "service", "impl");
    }

    @Test
    void theStopSetIsREADFromTheProductionConstantNotTranscribed() {
        assertThat(evaluator.genericTokens())
                .containsExactlyInAnyOrderElementsOf(Bm25SuppressionPolicy.GENERIC_TOKENS)
                .containsExactlyInAnyOrder("get", "set", "is", "has", "method", "name", "class",
                        "type", "value", "id");
    }

    @Test
    void aStopSetMemberIsNotADistinctiveToken() {
        assertThat(evaluator.distinctiveTokens("name")).isEmpty();
        assertThat(evaluator.distinctiveTokens("")).isEmpty();
    }

    @Test
    void aTokenResolvingByIdRecordsTheIdBranch() {
        QueryGroundingEvaluator.Resolution resolution =
                evaluator.resolve("java.class:org.openmrs.api.orderserviceimpl");

        assertThat(resolution.resolved()).isTrue();
        assertThat(resolution.branch()).isEqualTo("id");
        assertThat(resolution.artifactId())
                .isEqualTo("java.class:org.openmrs.api.orderserviceimpl");
    }

    @Test
    void aTokenResolvingByNameRecordsTheNameBranch() {
        QueryGroundingEvaluator.Resolution resolution = evaluator.resolve("patientservice");

        assertThat(resolution.resolved()).isTrue();
        assertThat(resolution.branch()).isEqualTo("name");
        assertThat(resolution.artifactId()).isEqualTo("java.class:org.openmrs.api.PatientService");
    }

    @Test
    void aTokenResolvingByQualifiedNameRecordsTheQualifiedNameBranch() {
        QueryGroundingEvaluator.Resolution resolution = evaluator.resolve("org.openmrs.orderfrequency");

        assertThat(resolution.resolved()).isTrue();
        assertThat(resolution.branch()).isEqualTo("qualifiedName");
        assertThat(resolution.artifactId()).isEqualTo("java.class:org.openmrs.OrderFrequency");
    }

    @Test
    void aTokenThatMatchesONLYByContainmentIsUNRESOLVED() {
        // `order` is a substring of OrderFrequency, OrderServiceImpl and its qualified name.
        // The containment branch (RetrievalService.java:2291-2293, PROBE @ 0.85) is EXCLUDED, and
        // excluding it RAISES both FA and GF -- the conservative direction (US4 cell 9).
        QueryGroundingEvaluator.Resolution resolution = evaluator.resolve("order");

        assertThat(resolution.resolved()).isFalse();
        assertThat(resolution.artifactId()).isNull();
        assertThat(resolution.branch()).isNull();
    }

    @Test
    void cbFiresOnANonEmptySetWithZeroResolutions() {
        List<String> tokens = evaluator.distinctiveTokens("PharmacyDispenseService");
        Map<String, QueryGroundingEvaluator.Resolution> resolutions = evaluator.resolveAll(tokens);

        assertThat(tokens).containsExactly("pharmacydispenseservice", "pharmacy", "dispense",
                "service");
        assertThat(resolutions.values()).allMatch(r -> !r.resolved());
        assertThat(evaluator.cbFired(tokens, resolutions)).isTrue();
        assertThat(evaluator.cbFiredUniversal(tokens, resolutions)).isTrue();
    }

    @Test
    void cbIsSILENTWhenAtLeastOneTokenResolvesWhileTheUniversalFormFIRES() {
        // The named inequality US4 cell 5 is pinned to: existential silent, universal firing, on ONE
        // record. It exists by construction and no population can take it away.
        List<String> tokens = evaluator.distinctiveTokens("PatientService callers");
        Map<String, QueryGroundingEvaluator.Resolution> resolutions = evaluator.resolveAll(tokens);

        assertThat(tokens).containsExactly("patientservice", "patient", "service", "callers");
        assertThat(resolutions.get("patientservice").resolved()).isTrue();
        assertThat(resolutions.get("callers").resolved()).isFalse();
        assertThat(evaluator.cbFired(tokens, resolutions)).isFalse();
        assertThat(evaluator.cbFiredUniversal(tokens, resolutions)).isTrue();
    }

    @Test
    void cbIsSILENTOnAnEmptySetTheVacuousCase() {
        List<String> tokens = evaluator.distinctiveTokens("name");
        Map<String, QueryGroundingEvaluator.Resolution> resolutions = evaluator.resolveAll(tokens);

        assertThat(tokens).isEmpty();
        assertThat(evaluator.cbFired(tokens, resolutions)).isFalse();
        assertThat(evaluator.cbFiredUniversal(tokens, resolutions)).isFalse();
    }

    @Test
    void everyTokenGetsAVerdictAndNoneIsSilentlyOmitted() {
        List<String> tokens = evaluator.distinctiveTokens("PatientServiceImpl");

        assertThat(evaluator.resolveAll(tokens)).containsOnlyKeys(tokens.toArray(new String[0]));
    }

    @Test
    void theEvaluatorIgnoresTheServedPageEntirelyAndDependsOnlyOnTheVocabulary() {
        // FR-005: C-B is a property of the query and the vocabulary. Removing the one artifact that
        // grounds the query is the ONLY thing that can change the verdict -- not a filter, not a
        // page size, not a budget, none of which this class can even see.
        List<Artifact> withoutPatientService = new ArrayList<>(QueryGroundingFixtures.vocabulary());
        withoutPatientService.removeIf(a -> "PatientService".equals(a.name()));
        QueryGroundingEvaluator narrowed = new QueryGroundingEvaluator(withoutPatientService);

        assertThat(evaluator.resolves("patientservice")).isTrue();
        assertThat(narrowed.resolves("patientservice")).isFalse();
    }

    @Test
    void theJvmDefaultLocaleIsStampedSoTheOneLocaleSensitiveDivergenceIsVisible() {
        assertThat(QueryGroundingEvaluator.jvmDefaultLocale())
                .isEqualTo(java.util.Locale.getDefault().toString());
    }

    // ── FR-014: the predicateVersion stamp is DERIVED, and the derivation is falsifiable ─────────

    @Test
    void theStampNamesRangesThatACTUALLYContainThePricedPredicateAtThisHead() {
        // The emit test is q369-gated and never runs in `clean verify`, so the WRITER's correctness
        // is asserted here. It went stale exactly once, on this feature's own ship: eleven lines
        // added earlier in RetrievalService.java moved the equality branch :2281-2290 -> :2292-2301,
        // and a fresh emit stamping the old numbers would have been refused by 369-probe.py's own
        // `predicate_version_drift` reader -- the run refusing itself for a line that moved above it.
        Map<String, String> version = QueryGroundingBatch.predicateVersion();

        assertThat(version).containsOnlyKeys("split", "stopSet", "equality", "excluded");
        assertThat(version.get("split")).startsWith("Bm25SuppressionPolicy.java:");
        assertThat(version.get("stopSet")).startsWith("Bm25SuppressionPolicy.java:");
        assertThat(version.get("equality")).startsWith("RetrievalService.java:");
        assertThat(version.get("excluded")).startsWith("RetrievalService.java:");

        // The reader's rule, applied here: the pinned construct must lie INSIDE the range the stamp
        // names. Re-read from disk rather than trusted, so this is a check and not a restatement.
        assertThat(sourceRange(version.get("split"))).contains("distinctiveQueryTokens");
        assertThat(sourceRange(version.get("stopSet"))).contains("GENERIC_TOKENS");
        assertThat(sourceRange(version.get("equality"))).contains("MatchPhase.EXACT");
        assertThat(sourceRange(version.get("excluded"))).contains("0.85");

        // And the two RetrievalService ranges are contiguous and disjoint: the priced equality
        // branch, then the containment branch it EXCLUDES.
        assertThat(endOf(version.get("equality")) + 1).isEqualTo(startOf(version.get("excluded")));
    }

    @Test
    void aChangeINSIDEThePricedPredicateIsREFUSEDRatherThanStamped() {
        // The falsifier for the cell above. A span that no longer holds its construct is a REAL
        // change to what was priced, and the writer must fail loudly at emit time instead of
        // stamping a range that the reader will later reject for reasons it cannot explain.
        assertThatThrownBy(() -> QueryGroundingBatch.anchor(
                QueryGroundingBatch.moduleSource("RetrievalService.java"),
                "private RankedResult match(Artifact artifact, String query) {", 0, 10,
                "MatchPhase.THIS_BRANCH_DOES_NOT_EXIST"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("predicate-body-changed");

        // And an absent signature is a refusal too, not a silent fallback to a transcribed constant.
        assertThatThrownBy(() -> QueryGroundingBatch.anchor(
                QueryGroundingBatch.moduleSource("RetrievalService.java"),
                "private RankedResult noSuchMethodSignature()", 0, 1, "x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("predicate-signature-absent");
    }

    private static int startOf(String stamp) {
        return Integer.parseInt(stamp.substring(stamp.indexOf(':') + 1, stamp.indexOf('-')));
    }

    private static int endOf(String stamp) {
        return Integer.parseInt(stamp.substring(stamp.indexOf('-') + 1));
    }

    /** The literal source lines the stamp names, re-read from disk. */
    private static String sourceRange(String stamp) {
        String fileName = stamp.substring(0, stamp.indexOf(':'));
        try {
            List<String> lines =
                    java.nio.file.Files.readAllLines(QueryGroundingBatch.moduleSource(fileName));
            return String.join("\n", lines.subList(startOf(stamp) - 1, endOf(stamp)));
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
