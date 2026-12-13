package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes;
import io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock;
import io.effective.retrieval.core.runtime.fixcontext.risk.SubScore;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 153 (T018) — the in-place {@code riskBlock(...)} wiring inside {@link FixContextReadModel}: each axis
 * fires from the right 086 state (blast from the pre-cap caller list; testGap from {@code coverage.notes()};
 * uncertainty from the neighbor lists; dataRisk from the entity-FQN/has_risk bounded reads); the entrypoint
 * amplifier; the disjointness perturbation (I-2); error packets carry {@code risk == null}.
 */
class FixContextReadModelRiskTest {

    private final FixContextReadModel model = new FixContextReadModel();

    private static final String SUBJECT = "java.method:com.example.Obs#setPerson(Person)";
    private static final String TYPE = "java.class:com.example.Obs";
    private static final String TYPE_FQN = "com.example.Obs";

    private SubScore axis(GraphSnapshot snapshot, String subjectId, String axisName) {
        return model.assemble(snapshot, subjectId).risk().subScores().stream()
                .filter(s -> s.name().equals(axisName)).findFirst().orElseThrow();
    }

    /** A java.class declaring type whose qualifiedName == FQN (so the entity-id derive resolves). */
    private static FixContextFixtures.Builder typedSubject(FixContextFixtures.Builder b) {
        return b.add(SUBJECT, "java.method", "setPerson", "a/Obs.java")
                .add(TYPE, "java.class", TYPE_FQN, "a/Obs.java")
                .declares(TYPE, SUBJECT);
    }

    @Test
    void blastFiresFromPreCapCallerCount() {
        FixContextFixtures.Builder b = typedSubject(FixContextFixtures.builder());
        for (int i = 0; i < 8; i++) {
            String caller = "java.method:com.example.C" + i + "#x()";
            b.add(caller, "java.method", "x", "c/C" + i + ".java")
                    .calls(caller, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        SubScore blast = axis(b.build(), SUBJECT, ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(blast.score()).isEqualTo(50); // 8 callers → bucket 50
        assertThat(blast.reasons()).contains(ChangeRiskCodes.MANY_CALLERS);
    }

    @Test
    void dataRiskFiresPersistedEntityMemberWhenDeclaringClassIsAnEntityWithMapsTo() {
        GraphSnapshot snapshot = typedSubject(FixContextFixtures.builder())
                .add("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN, "a/Obs.java")
                .add("db.table:obs", "db.table", "obs", "db/obs.sql")
                .mapsTo("jpa.entity:" + TYPE_FQN, "db.table:obs")
                .build();
        SubScore dataRisk = axis(snapshot, SUBJECT, ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(dataRisk.score()).isEqualTo(50);
        assertThat(dataRisk.reasons()).containsExactly(ChangeRiskCodes.PERSISTED_ENTITY_MEMBER);
        assertThat(dataRisk.missingEvidence()).doesNotContain(ChangeRiskCodes.NO_PERSISTENCE_LINK);
    }

    @Test
    void dataRiskFiresDeprecatedDeclarationOnHasRiskEdge() {
        GraphSnapshot snapshot = typedSubject(FixContextFixtures.builder())
                .add("migration.risk:obs-setperson", "migration.risk", "DEPRECATED", "a/Obs.java")
                .hasRisk(SUBJECT, "migration.risk:obs-setperson")
                .build();
        SubScore dataRisk = axis(snapshot, SUBJECT, ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(dataRisk.score()).isEqualTo(50);
        assertThat(dataRisk.reasons()).containsExactly(ChangeRiskCodes.DEPRECATED_DECLARATION);
    }

    @Test
    void dataRiskBothReasonsCombineToSeventyFive() {
        GraphSnapshot snapshot = typedSubject(FixContextFixtures.builder())
                .add("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN, "a/Obs.java")
                .add("db.table:obs", "db.table", "obs", "db/obs.sql")
                .mapsTo("jpa.entity:" + TYPE_FQN, "db.table:obs")
                .add("migration.risk:x", "migration.risk", "DEPRECATED", "a/Obs.java")
                .hasRisk(SUBJECT, "migration.risk:x")
                .build();
        SubScore dataRisk = axis(snapshot, SUBJECT, ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(dataRisk.score()).isEqualTo(75);
        assertThat(dataRisk.reasons()).containsExactly(
                ChangeRiskCodes.PERSISTED_ENTITY_MEMBER, ChangeRiskCodes.DEPRECATED_DECLARATION);
    }

    @Test
    void dataRiskZeroWithNoPersistenceLinkForNonEntity() {
        SubScore dataRisk = axis(typedSubject(FixContextFixtures.builder()).build(), SUBJECT,
                ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(dataRisk.score()).isZero();
        assertThat(dataRisk.missingEvidence()).containsExactly(ChangeRiskCodes.NO_PERSISTENCE_LINK);
    }

    @Test
    void entrypointAmplifierFiresOnClassLevelWebHandledBy() {
        String servlet = "web.servlet:com.example.Obs";
        GraphSnapshot snapshot = typedSubject(FixContextFixtures.builder())
                .add(servlet, "web.servlet", "ObsServlet", "web.xml")
                .webHandledBy(servlet, TYPE)
                .build();
        SubScore blast = axis(snapshot, SUBJECT, ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(blast.score()).isEqualTo(25); // 0 callers + 25 entrypoint
        assertThat(blast.reasons()).containsExactly(ChangeRiskCodes.PUBLIC_ENTRYPOINT);
    }

    @Test
    void entrypointAmplifierFiresOnMethodLevelSpringEndpoint() {
        String endpoint = "spring.endpoint:GET /obs";
        GraphSnapshot snapshot = typedSubject(FixContextFixtures.builder())
                .add(endpoint, "spring.endpoint", "GET /obs", "Controller.java")
                .springEndpointHandledBy(endpoint, SUBJECT)
                .build();
        SubScore blast = axis(snapshot, SUBJECT, ChangeRiskCodes.AXIS_BLAST_RADIUS);
        assertThat(blast.reasons()).contains(ChangeRiskCodes.PUBLIC_ENTRYPOINT);
    }

    // ===== I-2 disjointness perturbation: perturb ONE input field → EXACTLY one sub-score moves =====

    @Test
    void perturbingCoverageMovesOnlyTestGap() {
        // baseline: covered (callEvidenceCount > 0) via a tests edge → testGap 0.
        GraphSnapshot covered = typedSubject(FixContextFixtures.builder())
                .add("test.junit.method:T#m", "test.junit.method", "m", "t/T.java")
                .calls("test.junit.method:T#m", SUBJECT, Confidence.INFERRED, "exact-member", 1)
                .build();
        RiskBlock baseline = model.assemble(covered, SUBJECT).risk();

        // perturb: remove the covering call → testGap 50, NOTHING else moves.
        GraphSnapshot uncovered = typedSubject(FixContextFixtures.builder()).build();
        RiskBlock perturbed = model.assemble(uncovered, SUBJECT).risk();

        assertThat(scoreOf(baseline, ChangeRiskCodes.AXIS_TEST_GAP)).isZero();
        assertThat(scoreOf(perturbed, ChangeRiskCodes.AXIS_TEST_GAP)).isEqualTo(50);
        // blast/dataRisk/uncertainty unchanged.
        for (String axis : List.of(ChangeRiskCodes.AXIS_BLAST_RADIUS, ChangeRiskCodes.AXIS_DATA_RISK,
                ChangeRiskCodes.AXIS_UNCERTAINTY)) {
            assertThat(scoreOf(perturbed, axis)).as(axis).isEqualTo(scoreOf(baseline, axis));
        }
    }

    @Test
    void perturbingHeuristicCalleeMovesOnlyUncertainty() {
        // baseline: a clean INFERRED callee → uncertainty 0.
        GraphSnapshot clean = typedSubject(FixContextFixtures.builder())
                .add("java.method:dao#save", "java.method", "save", "Dao.java")
                .calls(SUBJECT, "java.method:dao#save", Confidence.INFERRED, "exact-member", 1)
                .build();
        RiskBlock baseline = model.assemble(clean, SUBJECT).risk();

        // perturb: make that callee HEURISTIC declaring-class-fallback → uncertainty 25.
        GraphSnapshot heur = typedSubject(FixContextFixtures.builder())
                .add("java.method:dao#save", "java.method", "save", "Dao.java")
                .calls(SUBJECT, "java.method:dao#save", Confidence.HEURISTIC, "declaring-class-fallback", 1)
                .build();
        RiskBlock perturbed = model.assemble(heur, SUBJECT).risk();

        assertThat(scoreOf(baseline, ChangeRiskCodes.AXIS_UNCERTAINTY)).isZero();
        assertThat(scoreOf(perturbed, ChangeRiskCodes.AXIS_UNCERTAINTY)).isEqualTo(25);
        for (String axis : List.of(ChangeRiskCodes.AXIS_TEST_GAP, ChangeRiskCodes.AXIS_BLAST_RADIUS,
                ChangeRiskCodes.AXIS_DATA_RISK)) {
            assertThat(scoreOf(perturbed, axis)).as(axis).isEqualTo(scoreOf(baseline, axis));
        }
    }

    @Test
    void errorPacketsCarryNullRisk() {
        assertThat(model.assemble(null, SUBJECT).risk()).isNull(); // not-indexed
        // Feature 266: java.class now RESOLVES (a roll-up packet); use java.field for the still-unsupported probe.
        GraphSnapshot nonMethod = FixContextFixtures.builder()
                .add("java.field:Foo#bar", "java.field", "bar", "Foo.java").build();
        assertThat(model.assemble(nonMethod, "java.field:Foo#bar").risk()).isNull(); // unsupported-kind
    }

    private static int scoreOf(RiskBlock block, String axis) {
        return block.subScores().stream().filter(s -> s.name().equals(axis))
                .findFirst().orElseThrow().score();
    }
}
