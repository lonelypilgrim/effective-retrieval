package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.recommendtests.CoverageGap;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsReadModel;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.core.runtime.recommendtests.RecommendedTest;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 152 T044 (SC-001..SC-010) — assume-gated corpus probe over a REAL openmrs-core index (mirrors
 * {@code ValidateRefactoringRuntimeTest}). SKIPPED unless {@code er.openmrs.root} (default
 * {@code /home/maks/projects/openmrs-core}) exists AND has been indexed. Once gated in, the §8 counts are HARD
 * assertions. Aggregate-only evidence: exact counts + ids; no corpus source is copied.
 *
 * <p>The {@code getPatientService} {@code impact-radius} count is the C-1-derived value measured from the real
 * read model at impl time (gate-2 O2 write-back): IMPACT_RADIUS_COUNT below; written back to spec Assumptions
 * + ANALYSIS.md.
 */
class RecommendTestsRuntimeTest {

    private static final String SAVE_PATIENT =
            "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)";
    private static final String SAVE_PATIENT_IDENTIFIER =
            "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatientIdentifier(PatientIdentifier)";
    private static final String GET_PATIENT_SERVICE =
            "java.method:org.openmrs.api.context.Context#getPatientService()";
    private static final String IMPL_ID_EQUALS = "java.method:org.openmrs.ImplementationId#equals(Object)";
    private static final String IMPL_ID_HASHCODE = "java.method:org.openmrs.ImplementationId#hashCode()";
    private static final String IMPL_ID_DESCRIPTION =
            "java.method:org.openmrs.ImplementationId#getDescription()";

    // gate-2 O2 write-back: the getPatientService impact-radius count measured from the real read model
    // (C-1 derivation: NEW call-evidence tests over the input-capped 50-node radius minus the subject's
    // direct tiers). Measured = 16. Written back to spec Assumptions + ANALYSIS.md.
    static final int IMPACT_RADIUS_COUNT = 16;

    private final RecommendTestsReadModel model = new RecommendTestsReadModel();

    private GraphSnapshot loadSnapshot() {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` first; skipping");
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private static long tierCount(List<RecommendedTest> tests, Tier tier) {
        return tests.stream().filter(t -> t.tier() == tier).count();
    }

    @Test
    void savePatientYields39CallEvidenceAnd14ClassNaming() {
        GraphSnapshot g = loadSnapshot();
        RecommendTestsResult r = model.recommend(g, List.of(SAVE_PATIENT), false, 1000);
        assertThat(r.ok()).isTrue();
        assertThat(tierCount(r.directEvidenceTests(), Tier.CALL_EVIDENCE)).isEqualTo(39);
        assertThat(tierCount(r.directEvidenceTests(), Tier.CLASS_NAMING)).isEqualTo(14);
        // every direct test carries an ACTUAL confidence, never a synthetic EXACT; covers savePatient.
        assertThat(r.directEvidenceTests()).allSatisfy(t -> {
            assertThat(t.confidence()).isIn("INFERRED", "HEURISTIC");
            assertThat(t.confidence()).isNotEqualTo("EXACT");
            assertThat(t.coversArtifacts()).extracting(e -> e.artifactId()).contains(SAVE_PATIENT);
        });
        // module = api; a ./mvnw -pl api command present.
        assertThat(r.directEvidenceTests()).allSatisfy(t -> {
            assertThat(t.module()).isEqualTo("api");
            assertThat(t.command()).startsWith("./mvnw -pl api test -Dtest=");
        });
    }

    @Test
    void savePatientClassNamingComesViaTheDeclaringClassDelegation() {
        // gate-2 C1 mechanism probe: the 14 class-naming tests are exactly the class-level coverage of the
        // declaring class PatientServiceImpl (the SECOND delegated coverage call), not a re-derived join.
        GraphSnapshot g = loadSnapshot();
        long methodOnlyClassNaming = tierCount(
                model.recommend(g, List.of(SAVE_PATIENT), false, 1000).directEvidenceTests(),
                Tier.CLASS_NAMING);
        assertThat(methodOnlyClassNaming).isEqualTo(14);
        // The declaring class alone surfaces those same class-naming tests (proving the mechanism).
        RecommendTestsResult classResult = model.recommend(g,
                List.of("java.class:org.openmrs.api.impl.PatientServiceImpl"), false, 1000);
        assertThat(tierCount(classResult.directEvidenceTests(), Tier.CLASS_NAMING)).isGreaterThanOrEqualTo(14);
    }

    @Test
    void dedupUnionOfTwoMethodsIs47WithOverlapZero() {
        GraphSnapshot g = loadSnapshot();
        RecommendTestsResult r = model.recommend(g,
                List.of(SAVE_PATIENT, SAVE_PATIENT_IDENTIFIER), false, 1000);
        long callEvidence = tierCount(r.directEvidenceTests(), Tier.CALL_EVIDENCE);
        assertThat(callEvidence).isEqualTo(47);
        // overlap 0: no call-evidence test lists BOTH ids.
        long bothIds = r.directEvidenceTests().stream()
                .filter(t -> t.tier() == Tier.CALL_EVIDENCE)
                .filter(t -> t.coversArtifacts().stream().anyMatch(e -> e.artifactId().equals(SAVE_PATIENT)))
                .filter(t -> t.coversArtifacts().stream()
                        .anyMatch(e -> e.artifactId().equals(SAVE_PATIENT_IDENTIFIER)))
                .count();
        assertThat(bothIds).isZero();
        // each test appears once.
        assertThat(r.directEvidenceTests().stream().map(RecommendedTest::testId).distinct().count())
                .isEqualTo(r.directEvidenceTests().size());
    }

    @Test
    void getPatientServiceRadiusIsCappedWithTwoDistinctSignals() {
        GraphSnapshot g = loadSnapshot();
        // raw type-filtered reverse radius = 222 (pinned).
        assertThat(model.reverseRadiusSize(g, GET_PATIENT_SERVICE)).isEqualTo(222);

        RecommendTestsResult r = model.recommend(g, List.of(GET_PATIENT_SERVICE), true, 50);
        // input radius cap (gate-2 O1): radiusTruncated + radiusOmittedCount = 222 - 50.
        assertThat(r.radiusTruncated()).isTrue();
        assertThat(r.radiusOmittedCount()).isEqualTo(222 - 50);
        // the impact-radius output (C-1 derivation: NEW tests over the capped radius minus direct tiers).
        assertThat(tierCount(r.extendedTests(), Tier.IMPACT_RADIUS)).isEqualTo(IMPACT_RADIUS_COUNT);
        assertThat(r.followupHandle()).isNotNull();
    }

    @Test
    void implementationIdTrioYieldsThreeNoTestLinkGaps() {
        // US2 / gate-2 I3: the three ImplementationId methods have NO DIRECT test path (call-evidence /
        // class-naming) → each a no-test-link gap with empty direct sets. Probed with includeExtended=false:
        // US2 is the DIRECT-evidence gap signal. (Real-data refinement: getDescription() DOES have
        // impact-radius coverage — its callers are tested — so the trio is NOT all-gaps when extended is on;
        // recorded in ANALYSIS.md. The DIRECT gap is the honest "write a test first" signal.)
        GraphSnapshot g = loadSnapshot();
        assumeTrue(g.exists(IMPL_ID_EQUALS) && g.exists(IMPL_ID_HASHCODE) && g.exists(IMPL_ID_DESCRIPTION),
                "ImplementationId trio absent — skipping");
        RecommendTestsResult r = model.recommend(g,
                List.of(IMPL_ID_EQUALS, IMPL_ID_HASHCODE, IMPL_ID_DESCRIPTION), false, 50);
        assertThat(r.ok()).isTrue();
        assertThat(r.directEvidenceTests()).isEmpty();
        assertThat(r.extendedTests()).isEmpty();
        assertThat(r.coverageGaps()).extracting(CoverageGap::artifactId, CoverageGap::reason)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(IMPL_ID_EQUALS, "no-test-link"),
                        org.assertj.core.groups.Tuple.tuple(IMPL_ID_HASHCODE, "no-test-link"),
                        org.assertj.core.groups.Tuple.tuple(IMPL_ID_DESCRIPTION, "no-test-link"));
        assertThat(r.caveat()).isNotBlank();
    }

    @Test
    void getDescriptionHasNoDirectTestYetHasImpactRadiusCoverageWhenExtended() {
        // 4b-#1 (the 149 lesson — pin the recorded SC-004 real-data deviation against the LIVE corpus, NOT a
        // premise): with includeExtended=FALSE getDescription() is a no-test-link DIRECT gap (the "write a test
        // first" signal US2 — asserted by implementationIdTrioYieldsThreeNoTestLinkGaps). With
        // includeExtended=TRUE the same subject is NOT a direct-evidence test BUT its tested callers surface as
        // impact-radius coverage — so by design (a subject covered ONLY via impact-radius is NOT a gap) it is
        // ABSORBED into extendedTests and NO LONGER reported as a no-test-link gap. Probed against real data:
        // the no-test-link gap does NOT survive includeExtended=true (the read model emits zero gaps here),
        // which is the honest behavior. This pins the deviation so a future change that silently flips it
        // (re-adding the subject as a phantom direct gap, or dropping the impact-radius coverage) fails.
        GraphSnapshot g = loadSnapshot();
        assumeTrue(g.exists(IMPL_ID_DESCRIPTION), "ImplementationId#getDescription absent — skipping");

        // includeExtended=false: the DIRECT-evidence gap signal (US2).
        RecommendTestsResult direct = model.recommend(g, List.of(IMPL_ID_DESCRIPTION), false, 50);
        assertThat(direct.ok()).isTrue();
        assertThat(direct.directEvidenceTests()).isEmpty();
        assertThat(direct.coverageGaps()).extracting(CoverageGap::artifactId, CoverageGap::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(IMPL_ID_DESCRIPTION, "no-test-link"));

        // includeExtended=true: NO direct-evidence test covers it, the impact-radius set is non-empty (its
        // callers are tested), and it is ABSORBED — NOT reported as a no-test-link gap (real-data refinement).
        RecommendTestsResult extended = model.recommend(g, List.of(IMPL_ID_DESCRIPTION), true, 50);
        assertThat(extended.ok()).isTrue();
        assertThat(extended.directEvidenceTests()).noneSatisfy(t ->
                assertThat(t.coversArtifacts()).extracting(e -> e.artifactId()).contains(IMPL_ID_DESCRIPTION));
        assertThat(extended.extendedTests()).isNotEmpty();
        assertThat(extended.extendedTests()).anySatisfy(t -> {
            assertThat(t.tier()).isEqualTo(Tier.IMPACT_RADIUS);
            assertThat(t.coversArtifacts()).extracting(e -> e.artifactId()).contains(IMPL_ID_DESCRIPTION);
        });
        assertThat(extended.coverageGaps())
                .as("getDescription is absorbed into impact-radius coverage, not a no-test-link gap")
                .extracting(CoverageGap::artifactId)
                .doesNotContain(IMPL_ID_DESCRIPTION);
    }

    @Test
    void mixedKindToleranceStaysOkWithPerArtifactGaps() {
        GraphSnapshot g = loadSnapshot();
        RecommendTestsResult r = model.recommend(g,
                List.of(SAVE_PATIENT, "db.table:catalog=@missing;schema=@missing;table=u:PATIENT",
                        "java.method:org.openmrs.Ghost#doesNotExist()"), false, 1000);
        assertThat(r.ok()).isTrue();
        assertThat(r.directEvidenceTests()).isNotEmpty();
        assertThat(r.coverageGaps()).extracting(CoverageGap::reason)
                .contains("kind-not-coverable", "not-indexed");
    }
}
