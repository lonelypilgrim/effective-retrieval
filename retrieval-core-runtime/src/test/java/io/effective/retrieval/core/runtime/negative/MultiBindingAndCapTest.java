package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T029, US4, FR-013/FR-018/R7, SC-006) — multi-binding merge counts ONCE toward the 50 cap;
 * per-constraint evidence overflow uses {@code evidenceTruncated}/{@code evidenceOmittedCount}; >50 constraints
 * → {@code truncated:true} + accurate block {@code omittedCount} (constraints only) + deterministic
 * {@code followupHandle}.
 */
class MultiBindingAndCapTest {

    private static GraphSnapshot snapshot() {
        return NegativeFixtures.builder()
                .add("java.method:s", "java.method", "s", "S.java", 1)
                .buildNoUnboundedScan();
    }

    private static Artifact subject(GraphSnapshot snapshot) {
        return snapshot.artifact("java.method:s").orElseThrow();
    }

    @Test
    void multiBindingIsOneConstraintWithEvidenceCappedAtTenAndCountsOnce() {
        // 13 bindings → ONE constraint, evidence capped at 10, evidenceOmittedCount==3, counts ONCE toward 50.
        List<RawConstraint.Fact> facts = new ArrayList<>();
        for (int i = 0; i < 13; i++) {
            String id = String.format("mybatis.statement:s%02d", i);
            facts.add(new RawConstraint.Fact(
                    new ConstraintEvidence("mybatis.statement", id, "x.xml", i + 1, null), Confidence.EXACT));
        }
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r", facts);
        GraphSnapshot snapshot = snapshot();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel(
                List.of(NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT, null, null);

        assertThat(block.constraints()).hasSize(1);
        NegativeConstraint c = block.constraints().get(0);
        assertThat(c.evidence()).hasSize(NegativeConstraintsReadModel.MAX_EVIDENCE);
        assertThat(c.evidenceTruncated()).isTrue();
        assertThat(c.evidenceOmittedCount()).isEqualTo(3);
        // evidence is sorted ascending by id → first 10 are s00..s09.
        assertThat(c.evidence().get(0).id()).isEqualTo("mybatis.statement:s00");
        assertThat(c.evidence().get(9).id()).isEqualTo("mybatis.statement:s09");
        // block-level: ONE constraint, never truncated by the 50-cap.
        assertThat(block.truncated()).isFalse();
        assertThat(block.omittedCount()).isZero();
    }

    @Test
    void moreThanFiftyConstraintsTruncatesWithAccurateOmittedCountAndFollowup() {
        // 55 distinct single-binding constraints (distinct codes simulated by distinct primary-evidence ids).
        List<RawConstraint> raws = new ArrayList<>();
        for (int i = 0; i < 55; i++) {
            String id = String.format("changeset.creates_table:c%02d", i);
            raws.add(new RawConstraint(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION,
                    Severity.DO_NOT, "r",
                    List.of(new RawConstraint.Fact(
                            new ConstraintEvidence("changeset.creates_table", id, "c.xml", 1, null),
                            Confidence.EXACT))));
        }
        GraphSnapshot snapshot = snapshot();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION, raws)))
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT, null, null);

        assertThat(block.constraints()).hasSize(NegativeConstraintsReadModel.MAX_CONSTRAINTS);
        assertThat(block.truncated()).isTrue();
        assertThat(block.omittedCount()).isEqualTo(5);
        assertThat(block.followupHandle()).isNotBlank().startsWith("negativeConstraints@after=");
        assertThat(block.clean()).isFalse();
    }
}
