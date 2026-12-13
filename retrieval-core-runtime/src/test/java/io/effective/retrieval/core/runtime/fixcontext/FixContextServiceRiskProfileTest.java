package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.risk.ChangeRiskCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 153/181 (T017 / FR-009/014, I3) — the FIRST query-time config load in the fix-context path. Feature
 * 181 RE-POINTS the risk weights from {@code retrieval-profile.yml pluginSettings.changeRisk.weights} into the
 * single {@code .er/risk-rules.yaml} file (FR-009; pre-public waiver), resolved by {@code RiskRulesConfigLoader}.
 * No config → DEFAULT + empty warnings; a malformed override → DEFAULT + the warning surfaced in
 * {@code risk.configWarnings}; a valid re-weight shifts the dominant axis; the not-indexed path still returns
 * the (risk-less) error envelope.
 */
class FixContextServiceRiskProfileTest {

    private final FixContextService service = new FixContextService();
    // A multi-axis subject (blast 100 + dataRisk 50) so a re-weight visibly shifts the dominant axis (I-4).
    private static final String SUBJECT = "java.method:com.example.Obs#setPerson(Person)";
    private static final String TYPE = "java.class:com.example.Obs";
    private static final String TYPE_FQN = "com.example.Obs";

    private Path indexedRoot(Path root) throws Exception {
        GraphSnapshotStore store = new GraphSnapshotStore();
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "setPerson", "a/Obs.java")
                .add(TYPE, "java.class", TYPE_FQN, "a/Obs.java")
                .add("jpa.entity:" + TYPE_FQN, "jpa.entity", TYPE_FQN, "a/Obs.java")
                .add("db.table:obs", "db.table", "obs", "db/obs.sql")
                .add("test.junit.method:com.example.ObsTest#setPerson", "test.junit.method", "setPerson",
                        "t/ObsTest.java")
                .declares(TYPE, SUBJECT)
                .mapsTo("jpa.entity:" + TYPE_FQN, "db.table:obs")
                // covering call-evidence → testGap 0 (so the I-4 re-weight pins dataRisk, not a tied testGap).
                .calls("test.junit.method:com.example.ObsTest#setPerson", SUBJECT, Confidence.INFERRED,
                        "exact-member", 1);
        for (int i = 0; i < 100; i++) {
            String caller = "java.method:com.example.C" + i + "#x()";
            b.add(caller, "java.method", "x", "c/C" + i + ".java")
                    .calls(caller, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(snapshotPath.getParent());
        store.save(snapshotPath, b.build());
        return root;
    }

    @Test
    void noProfileUsesDefaultWeightsAndEmptyWarnings(@TempDir Path root) throws Exception {
        indexedRoot(root);
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.risk().weights()).containsEntry(ChangeRiskCodes.AXIS_BLAST_RADIUS, 10000);
        assertThat(packet.risk().configWarnings()).isEmpty();
        // DEFAULT weights: blast 100 dominates dataRisk 50 → HIGH / blastRadius.
        assertThat(packet.risk().overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
        assertThat(packet.risk().dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_BLAST_RADIUS);
    }

    @Test
    void validReweightShiftsDominantAxisDeterministically(@TempDir Path root) throws Exception {
        indexedRoot(root);
        writeRiskRules(root, "weights:\n  blastRadius: 3000\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        // blast weighted = min(100, 100 × 3000 / 10000) = 30 < dataRisk 50 → MEDIUM / dataRisk.
        assertThat(packet.risk().overall().band()).isEqualTo(ChangeRiskCodes.BAND_MEDIUM);
        assertThat(packet.risk().dominantAxis()).isEqualTo(ChangeRiskCodes.AXIS_DATA_RISK);
        assertThat(packet.risk().weights()).containsEntry(ChangeRiskCodes.AXIS_BLAST_RADIUS, 3000);
        assertThat(packet.risk().configWarnings()).isEmpty();
    }

    @Test
    void malformedOverrideFallsBackToDefaultWithConfigWarning(@TempDir Path root) throws Exception {
        indexedRoot(root);
        writeRiskRules(root, "weights:\n  blastRadius: -5\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        assertThat(packet.risk().configWarnings()).containsExactly(ChangeRiskCodes.MALFORMED_SETTINGS);
        assertThat(packet.risk().weights()).containsEntry(ChangeRiskCodes.AXIS_BLAST_RADIUS, 10000);
    }

    @Test
    void unknownKeyOverrideSurfacesUnknownKeyWarning(@TempDir Path root) throws Exception {
        indexedRoot(root);
        writeRiskRules(root, "weights:\n  speed: 5000\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        assertThat(packet.risk().configWarnings()).containsExactly(ChangeRiskCodes.UNKNOWN_KEY);
    }

    @Test
    void projectRuleFiresEndToEndWithProjectNamespacedCode(@TempDir Path root) throws Exception {
        indexedRoot(root);
        // Add a project rule on the blastRadius axis over an existing fact; the subject (100 callers) satisfies it.
        writeRiskRules(root, "rules:\n"
                + "  - id: hugeFanout\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: inboundCallerCount, op: \">\", operand: 50 }]\n"
                + "    score: 0\n"
                + "    reasonCode: project.huge_fanout\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        var blast = packet.risk().subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_BLAST_RADIUS)).findFirst().orElseThrow();
        // the project rule's code attaches alongside the default MANY_CALLERS (the subject has 100 callers).
        assertThat(blast.reasons()).contains("project.huge_fanout", ChangeRiskCodes.MANY_CALLERS);
        assertThat(packet.risk().configWarnings()).isEmpty();
    }

    @Test
    void unknownFactProjectRuleSurfacesUnknownFactDiagnosticOnRiskBlock(@TempDir Path root) throws Exception {
        indexedRoot(root);
        writeRiskRules(root, "rules:\n"
                + "  - id: bogus\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: notAFact, op: \">\", operand: 0 }]\n"
                + "    score: 50\n"
                + "    reasonCode: project.bogus\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        // The NEW diagnostic surfaces on the risk block; the rest of the (default) set still scores.
        assertThat(packet.risk().configWarnings())
                .containsExactly(io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleCodes.UNKNOWN_FACT);
        assertThat(packet.risk().overall().band()).isEqualTo(ChangeRiskCodes.BAND_HIGH);
    }

    // ===== feature 189 (US2): the opt-in crossed_boundary_count rule, end-to-end through the service =====

    private static final String CROSS_SUBJECT = "java.method:com.example.api.Svc#run()";

    /** An indexed root whose subject (module {@code api}) has callers in modules {@code web} + {@code svc}. */
    private Path crossModuleRoot(Path root) throws Exception {
        String type = "java.class:com.example.api.Svc";
        String callerWeb = "java.method:com.example.web.W#w()";
        String callerSvc = "java.method:com.example.svc.S#s()";
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .addInModule(CROSS_SUBJECT, "java.method", "run", "api/Svc.java", "api")
                .addInModule(type, "java.class", "com.example.api.Svc", "api/Svc.java", "api")
                .addInModule(callerWeb, "java.method", "w", "web/W.java", "web")
                .addInModule(callerSvc, "java.method", "s", "svc/S.java", "svc")
                .declares(type, CROSS_SUBJECT)
                .calls(callerWeb, CROSS_SUBJECT, Confidence.INFERRED, "exact-member", 1)
                .calls(callerSvc, CROSS_SUBJECT, Confidence.INFERRED, "exact-member", 1);
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(snapshotPath.getParent());
        new GraphSnapshotStore().save(snapshotPath, b.build());
        return root;
    }

    @Test
    void enabledBoundaryRuleLoadsAndFiresEndToEndOnACrossModuleSubject(@TempDir Path root) throws Exception {
        crossModuleRoot(root);
        // The EXACT shape feature 181 rejected at load (reserved fact) — now loads AND fires (US2 AC-1/AC-2).
        writeRiskRules(root, "rules:\n"
                + "  - id: boundary\n"
                + "    axis: blastRadius\n"
                + "    conditions: [{ fact: crossed_boundary_count, op: \">\", operand: 1 }]\n"
                + "    scoreDelta: 25\n"
                + "    reasonCode: project.boundary\n");
        FixContextPacket packet = service.assemble(root, CROSS_SUBJECT, new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.risk().configWarnings()).isEmpty(); // zero rejection diagnostics
        // crossModule projection sees the same 2 distinct crossed modules the fact counted (FR-012).
        assertThat(packet.crossModule().modules()).containsExactly("svc", "web");
        var blast = packet.risk().subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_BLAST_RADIUS)).findFirst().orElseThrow();
        // 2 callers → bucket 25; the fired boundary scoreDelta adds exactly +25 → 50.
        assertThat(blast.reasons()).containsOnlyOnce("project.boundary");
        assertThat(blast.score()).isEqualTo(50);
    }

    @Test
    void crossModuleSubjectUnderDefaultRulesIsUnchangedByTheComputedFact(@TempDir Path root) throws Exception {
        crossModuleRoot(root);
        // NO .er/risk-rules.yaml → defaults; blastRadius.boundary stays enabled:false (FR-011): the
        // computed nonzero fact contributes nothing — score is the pure 2-caller bucket, no boundary code.
        FixContextPacket packet = service.assemble(root, CROSS_SUBJECT, new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        var blast = packet.risk().subScores().stream()
                .filter(s -> s.name().equals(ChangeRiskCodes.AXIS_BLAST_RADIUS)).findFirst().orElseThrow();
        assertThat(blast.score()).isEqualTo(25); // bucket(2) only — no boundary delta
        assertThat(blast.reasons()).doesNotContain(
                io.effective.retrieval.core.runtime.fixcontext.risk.RiskRuleCodes.CROSSED_MODULE_BOUNDARY,
                "project.boundary");
        assertThat(packet.risk().configWarnings()).isEmpty();
    }

    private static void writeRiskRules(Path root, String yaml) throws Exception {
        Path file = root.resolve(".er").resolve("risk-rules.yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, yaml);
    }

    @Test
    void notIndexedPathStillReturnsRiskLessErrorEnvelope(@TempDir Path root) {
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
        assertThat(packet.risk()).isNull();
    }
}
