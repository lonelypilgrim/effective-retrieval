package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskWeights;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.fixcontext.risk.SubScore;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T030, the 149 real-served-artifact gate) — assume-gated corpus probe over a REAL openmrs-core
 * index (mirrors {@code ValidateRefactoringRuntimeTest}). SKIPPED unless {@code er.openmrs.root} exists AND is
 * indexed. Gated in, the §6 sub-scores/buckets/reasons/dominantAxis/band are HARD assertions on the REAL served
 * risk block. Aggregate-only evidence: exact counts + ids; no corpus source is copied.
 */
class ChangeRiskRuntimeTest {

    private static final String GET_PATIENT_SERVICE =
            "java.method:org.openmrs.api.context.Context#getPatientService()";
    private static final String SAVE_PATIENT =
            "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)";
    private static final String OBS_SET_PERSON = "java.method:org.openmrs.Obs#setPerson(Person)";
    private static final String ALLERGY_GET_COMMENT = "java.method:org.openmrs.Allergy#getComment()";
    private static final String GET_ACTIVE_IDENTIFIERS =
            "java.method:org.openmrs.Patient#getActiveIdentifiers()";
    private static final String DISPATCHER_INIT =
            "java.method:org.openmrs.web.DispatcherServlet#init(ServletConfig)";

    private final FixContextReadModel model = new FixContextReadModel();

    private GraphSnapshot loadSnapshot() {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` first; skipping");
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private RiskBlock risk(GraphSnapshot g, String subjectId) {
        FixContextPacket packet = model.assemble(g, subjectId);
        assertThat(packet.status()).as(subjectId).isEqualTo(FixContextPacket.STATUS_OK);
        return packet.risk();
    }

    private static SubScore axis(RiskBlock risk, String name) {
        return risk.subScores().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void getPatientServiceIsBlastHubWithCleanUncertainty() {
        RiskBlock risk = risk(loadSnapshot(), GET_PATIENT_SERVICE);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS).score()).isEqualTo(100);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS).reasons())
                .contains(ChangeRiskCodes.MANY_CALLERS);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_UNCERTAINTY).score()).isZero();
        assertThat(axis(risk, ChangeRiskCodes.AXIS_UNCERTAINTY).reasons()).isEmpty();
        assertThat(axis(risk, ChangeRiskCodes.AXIS_DATA_RISK).score()).isZero();
        assertThat(axis(risk, ChangeRiskCodes.AXIS_DATA_RISK).missingEvidence())
                .contains(ChangeRiskCodes.NO_PERSISTENCE_LINK);
        assertThat(risk.overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(risk.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
    }

    @Test
    void savePatientHasHeuristicCalleeCountedOnce() {
        RiskBlock risk = risk(loadSnapshot(), SAVE_PATIENT);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS).score()).isEqualTo(75);
        // C1 dedup: 1 HEURISTIC declaring-class-fallback callee → uncertainty 25, counted ONCE.
        SubScore uncertainty = axis(risk, ChangeRiskCodes.AXIS_UNCERTAINTY);
        assertThat(uncertainty.score()).isEqualTo(25);
        assertThat(uncertainty.reasons()).contains(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_DATA_RISK).score()).isZero();
        assertThat(axis(risk, ChangeRiskCodes.AXIS_DATA_RISK).missingEvidence())
                .contains(ChangeRiskCodes.NO_PERSISTENCE_LINK);
        assertThat(risk.overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(risk.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
    }

    @Test
    void obsSetPersonFiresPersistedEntityMemberAndReweightFlipsDominantAxis() {
        GraphSnapshot g = loadSnapshot();
        RiskBlock risk = risk(g, OBS_SET_PERSON);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS).score()).isEqualTo(100);
        SubScore dataRisk = axis(risk, ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(dataRisk.score()).isEqualTo(50);
        assertThat(dataRisk.reasons()).containsExactly(ChangeRiskCodes.PERSISTED_ENTITY_MEMBER);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_UNCERTAINTY).score()).isZero();
        assertThat(risk.overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(risk.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);

        // I-4 re-weight: blast weight 3000 → blast weighted 30 < dataRisk 50 → MEDIUM / dataRisk.
        RiskBlock reweighted = model.assemble(g, OBS_SET_PERSON,
                new ChangeRiskWeights(10000, 3000, 10000, 10000), List.of()).risk();
        assertThat(reweighted.overall().band()).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(reweighted.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_DATA_RISK);
    }

    @Test
    void allergyGetCommentFiresBothDataRiskReasons() {
        RiskBlock risk = risk(loadSnapshot(), ALLERGY_GET_COMMENT);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS).score()).isEqualTo(25);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS).reasons())
                .doesNotContain(ChangeRiskCodes.MANY_CALLERS);
        SubScore dataRisk = axis(risk, ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(dataRisk.score()).isEqualTo(75);
        assertThat(dataRisk.reasons()).containsExactly(
                ChangeRiskCodes.PERSISTED_ENTITY_MEMBER, ChangeRiskCodes.DEPRECATED_DECLARATION);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_TEST_GAP).score()).isEqualTo(50);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_TEST_GAP).reasons())
                .containsExactly(ChangeRiskCodes.NO_COVERING_TESTS);
        assertThat(risk.overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(risk.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_DATA_RISK);
    }

    @Test
    void getActiveIdentifiersIsMultiAxisWithHeuristicCallee() {
        RiskBlock risk = risk(loadSnapshot(), GET_ACTIVE_IDENTIFIERS);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS).score()).isEqualTo(50);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_DATA_RISK).score()).isEqualTo(50);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_DATA_RISK).reasons())
                .contains(ChangeRiskCodes.PERSISTED_ENTITY_MEMBER);
        SubScore uncertainty = axis(risk, ChangeRiskCodes.AXIS_UNCERTAINTY);
        assertThat(uncertainty.score()).isEqualTo(25);
        assertThat(uncertainty.reasons()).contains(ChangeRiskCodes.HEURISTIC_LINKS_ONLY);
        // I-1 write-back (MEASURED): SERVED testGap for Patient#getActiveIdentifiers() is COVERED (0) — it HAS
        // call-evidence coverage. So overall = max(blast 50, dataRisk 50) = 50 MEDIUM, dominantAxis blastRadius
        // (blast precedes dataRisk in the tie order). Pinned from the real served packet.
        assertThat(axis(risk, ChangeRiskCodes.AXIS_TEST_GAP).score()).isZero();
        assertThat(risk.overall().band()).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(risk.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
    }

    @Test
    void dispatcherInitFiresPublicEntrypointAmplifier() {
        RiskBlock risk = risk(loadSnapshot(), DISPATCHER_INIT);
        SubScore blast = axis(risk, ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(blast.reasons()).contains(ChangeRiskCodes.PUBLIC_ENTRYPOINT);
        // 1 inbound caller (bucket 0) + 25 entrypoint = 25.
        assertThat(blast.score()).isEqualTo(25);
        assertThat(axis(risk, ChangeRiskCodes.AXIS_DATA_RISK).missingEvidence())
                .contains(ChangeRiskCodes.NO_PERSISTENCE_LINK);
        // I-1 write-back: SERVED testGap for the servlet-init is UNCOVERED (50, NO_COVERING_TESTS) → overall
        // MEDIUM, dominantAxis testGap (tie with blast 25 loses to testGap 50). Pinned from the real packet.
        assertThat(axis(risk, ChangeRiskCodes.AXIS_TEST_GAP).score()).isEqualTo(50);
        assertThat(risk.overall().band()).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(risk.dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_TEST_GAP);
    }

    @Test
    void configWarningsChannelSurfacesMalformedAndUnknownCodes() {
        GraphSnapshot g = loadSnapshot();
        // malformed weight → DEFAULT + the malformed code.
        RiskBlock malformed = model.assemble(g, GET_PATIENT_SERVICE, ChangeRiskWeights.DEFAULT,
                List.of(ChangeRiskCodes.MALFORMED_SETTINGS)).risk();
        assertThat(malformed.configWarnings()).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
        // valid/absent → empty.
        RiskBlock valid = risk(g, GET_PATIENT_SERVICE);
        assertThat(valid.configWarnings()).isEmpty();
    }
}
