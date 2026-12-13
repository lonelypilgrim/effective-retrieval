package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T027, US4) — clean-true honesty + mixed-confidence weakest-link downgrade via the real read
 * model dispatch.
 */
class ComposeBehaviorTest {

    private static GraphSnapshot snapshot() {
        return NegativeFixtures.builder()
                .add("java.method:s", "java.method", "s", "S.java", 1)
                .buildNoUnboundedScan();
    }

    private static Artifact subject(GraphSnapshot snapshot) {
        return snapshot.artifact("java.method:s").orElseThrow();
    }

    @Test
    void resolvedSubjectWithNoHazardIsCleanTrueAndBlockPresent() {
        GraphSnapshot snapshot = snapshot();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel()
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT, null, null);
        assertThat(block).isNotNull();
        assertThat(block.clean()).isTrue();
        assertThat(block.constraints()).isEmpty();
        assertThat(block.truncated()).isFalse();
        assertThat(block.configWarnings()).isEmpty();
    }

    @Test
    void constraintDrawingOnOneExactAndOneInferredFactIsAdvisory() {
        ConstraintEvidence exact = new ConstraintEvidence("mybatis.statement", "a", "a.xml", 1, null);
        ConstraintEvidence inferred = new ConstraintEvidence("mybatis.statement", "b", "b.xml", 2, null);
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(exact, Confidence.EXACT),
                        new RawConstraint.Fact(inferred, Confidence.INFERRED)));
        GraphSnapshot snapshot = snapshot();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel(
                List.of(NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT, null, null);
        NegativeConstraint c = block.constraints().get(0);
        assertThat(c.severity()).isEqualTo(Severity.ADVISORY);
        assertThat(c.confidence()).isEqualTo(Confidence.INFERRED);
        // both facts still enumerated as evidence (weakest-link governs severity, not evidence membership).
        assertThat(c.evidence()).hasSize(2);
    }

    @Test
    void disabledRuleIsSilentlySuppressed() {
        ConstraintEvidence exact = new ConstraintEvidence("mybatis.statement", "a", "a.xml", 1, null);
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(exact, Confidence.EXACT)));
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                java.util.Map.of("negativeConstraints", java.util.Map.of("disabledRules",
                        List.of(NegativeConstraintCodes.DO_NOT_RENAME))), null);
        GraphSnapshot snapshot = snapshot();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel(
                List.of(NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .compose(snapshot, subject(snapshot), config, null, null);
        assertThat(block.clean()).isTrue();
    }

    @Test
    void downgradeConfigTurnsDoNotIntoAdvisory() {
        ConstraintEvidence exact = new ConstraintEvidence("mybatis.statement", "a", "a.xml", 1, null);
        RawConstraint raw = new RawConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT, "r",
                List.of(new RawConstraint.Fact(exact, Confidence.EXACT)));
        NegativeConstraintsConfig config = NegativeConstraintsConfig.fromProfile(
                java.util.Map.of("negativeConstraints", java.util.Map.of("downgradeToAdvisory",
                        List.of(NegativeConstraintCodes.DO_NOT_RENAME))), null);
        GraphSnapshot snapshot = snapshot();
        NegativeConstraint c = new NegativeConstraintsReadModel(
                List.of(NegativeFixtures.stubRule(NegativeConstraintCodes.DO_NOT_RENAME, List.of(raw))))
                .compose(snapshot, subject(snapshot), config, null, null)
                .constraints().get(0);
        assertThat(c.severity()).isEqualTo(Severity.ADVISORY);
        // confidence still EXACT — downgrade is a severity action, not a confidence change (FR-016).
        assertThat(c.confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void configWarningsAreSortedDistinctAndCarriedOntoBlock() {
        GraphSnapshot snapshot = snapshot();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel()
                .compose(snapshot, subject(snapshot), NegativeConstraintsConfig.DEFAULT,
                        List.of("negative.config.unknown_rule", "negative.config.malformed_glob",
                                "negative.config.unknown_rule"), null);
        assertThat(block.configWarnings())
                .containsExactly("negative.config.malformed_glob", "negative.config.unknown_rule");
    }
}
