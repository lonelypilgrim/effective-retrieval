package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 — read-model dispatch + auto-suppress + the byte budget. A rule whose {@code appliesTo} returns
 * false for the subject kind never runs; a null snapshot/subject yields a clean block; the byte budget trims
 * deterministically when the count-capped block is still too large.
 */
class ReadModelDispatchTest {

    private static GraphSnapshot methodSnapshot() {
        return NegativeFixtures.builder()
                .add("java.method:m", "java.method", "m", "M.java", 1)
                .buildNoUnboundedScan();
    }

    private static Artifact subject(GraphSnapshot snapshot, String id) {
        return snapshot.artifact(id).orElseThrow();
    }

    @Test
    void nullSnapshotYieldsCleanBlockWithSortedWarnings() {
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel()
                .compose(null, null, NegativeConstraintsConfig.DEFAULT,
                        List.of("negative.config.unknown_rule", "negative.config.malformed_glob"), null);
        assertThat(block.clean()).isTrue();
        assertThat(block.configWarnings())
                .containsExactly("negative.config.malformed_glob", "negative.config.unknown_rule");
    }

    @Test
    void ruleNotApplicableToKindNeverContributes() {
        // a stub rule that throws if evaluated, but never applies to a java.method subject.
        NegativeConstraintRule wrongKind = new NegativeConstraintRule() {
            @Override
            public String code() {
                return NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION;
            }

            @Override
            public boolean appliesTo(Artifact subject) {
                return "db.table".equals(subject.kind());
            }

            @Override
            public List<RawConstraint> evaluate(GraphSnapshot s, Artifact subj,
                                                NegativeConstraintsConfig config, List<String> diagnostics) {
                throw new AssertionError("must not evaluate a rule that does not apply to the subject kind");
            }
        };
        GraphSnapshot snapshot = methodSnapshot();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel(List.of(wrongKind))
                .compose(snapshot, subject(snapshot, "java.method:m"), NegativeConstraintsConfig.DEFAULT,
                        null, null);
        assertThat(block.clean()).isTrue();
    }

    @Test
    void byteBudgetTrimsDeterministicallyWhenCountCappedBlockIsStillTooLarge() {
        // 50 constraints, each with very long evidence ids → exceeds BLOCK_BYTE_BUDGET; trimmed below 50.
        List<RawConstraint> raws = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            List<RawConstraint.Fact> facts = new ArrayList<>();
            for (int j = 0; j < 10; j++) {
                String id = "changeset.creates_table:" + "x".repeat(400) + i + "-" + j;
                facts.add(new RawConstraint.Fact(
                        new ConstraintEvidence("changeset.creates_table", id, "p".repeat(200), j, "d"),
                        Confidence.EXACT));
            }
            raws.add(new RawConstraint(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION,
                    Severity.DO_NOT, "r".repeat(120), facts));
        }
        GraphSnapshot snapshot = methodSnapshot();
        NegativeConstraintsBlock first = new NegativeConstraintsReadModel(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION, raws)))
                .compose(snapshot, subject(snapshot, "java.method:m"), NegativeConstraintsConfig.DEFAULT,
                        null, null);
        assertThat(first.constraints().size())
                .isLessThan(NegativeConstraintsReadModel.MAX_CONSTRAINTS);
        assertThat(first.truncated()).isTrue();
        assertThat(first.followupHandle()).isNotBlank();
        // deterministic: re-composing trims to the same count + equal block.
        NegativeConstraintsBlock second = new NegativeConstraintsReadModel(List.of(
                NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION, raws)))
                .compose(snapshot, subject(snapshot, "java.method:m"), NegativeConstraintsConfig.DEFAULT,
                        null, null);
        assertThat(first).isEqualTo(second);
    }
}
