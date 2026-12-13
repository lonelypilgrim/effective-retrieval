package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 166 (T003) — record invariants for {@link NegativeConstraintsBlock} / {@link NegativeConstraint} /
 * {@link ConstraintEvidence}: the {@code clean} derivation, immutable list copies, the sole canonical
 * constructor (155 lesson: no defaulting overload), and rejection of an inconsistent {@code clean}/truncation.
 */
class NegativeConstraintsBlockTest {

    private static ConstraintEvidence evidence(String type, String id) {
        return new ConstraintEvidence(type, id, "X.java", 1, null);
    }

    private static NegativeConstraint exactConstraint(String code, String evidenceId) {
        return new NegativeConstraint(code, Severity.DO_NOT, "reason", Confidence.EXACT,
                List.of(evidence("mybatis.statement", evidenceId)), false, 0);
    }

    @Test
    void cleanIsTrueExactlyWhenEmptyAndNotTruncated() {
        NegativeConstraintsBlock block = new NegativeConstraintsBlock(true, List.of(), false, 0, null, List.of());
        assertThat(block.clean()).isTrue();
        assertThat(block.constraints()).isEmpty();
        assertThat(block.truncated()).isFalse();
        assertThat(block.omittedCount()).isZero();
        assertThat(block.followupHandle()).isNull();
    }

    @Test
    void cleanIsFalseWhenConstraintsPresent() {
        NegativeConstraintsBlock block = new NegativeConstraintsBlock(false,
                List.of(exactConstraint(NegativeConstraintCodes.DO_NOT_RENAME, "mybatis.statement:s")),
                false, 0, null, List.of());
        assertThat(block.clean()).isFalse();
        assertThat(block.constraints()).hasSize(1);
    }

    @Test
    void rejectsInconsistentCleanFlag() {
        assertThatThrownBy(() -> new NegativeConstraintsBlock(true,
                List.of(exactConstraint(NegativeConstraintCodes.DO_NOT_RENAME, "mybatis.statement:s")),
                false, 0, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("clean");
    }

    @Test
    void rejectsTruncatedWithoutOmittedCount() {
        assertThatThrownBy(() -> new NegativeConstraintsBlock(false, List.of(), true, 0, "h", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truncated");
    }

    @Test
    void rejectsTruncatedWithoutFollowupHandle() {
        assertThatThrownBy(() -> new NegativeConstraintsBlock(false,
                List.of(exactConstraint(NegativeConstraintCodes.DO_NOT_RENAME, "mybatis.statement:s")),
                true, 3, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("followupHandle");
    }

    @Test
    void rejectsFollowupHandleWhenNotTruncated() {
        assertThatThrownBy(() -> new NegativeConstraintsBlock(true, List.of(), false, 0, "h", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("null followupHandle");
    }

    @Test
    void constraintsAndConfigWarningsAreImmutableCopies() {
        List<NegativeConstraint> source = new ArrayList<>();
        source.add(exactConstraint(NegativeConstraintCodes.DO_NOT_RENAME, "mybatis.statement:s"));
        List<String> warnings = new ArrayList<>(List.of(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE));
        NegativeConstraintsBlock block = new NegativeConstraintsBlock(false, source, false, 0, null, warnings);
        source.clear();
        warnings.clear();
        assertThat(block.constraints()).hasSize(1);
        assertThat(block.configWarnings()).containsExactly(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE);
        assertThatThrownBy(() -> block.constraints().add(
                exactConstraint(NegativeConstraintCodes.DO_NOT_MOVE_CLASS, "x")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void constraintRejectsDoNotWithUncertainConfidence() {
        assertThatThrownBy(() -> new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT,
                "reason", Confidence.INFERRED, List.of(evidence("t", "id")), false, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DO_NOT requires a certain");
    }

    @Test
    void constraintAllowsAdvisoryWithUncertainConfidence() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_EDIT_GENERATED,
                Severity.ADVISORY, "reason", Confidence.HEURISTIC, List.of(evidence("t", "id")), false, 0);
        assertThat(constraint.severity()).isEqualTo(Severity.ADVISORY);
        assertThat(constraint.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void constraintRejectsInconsistentEvidenceTruncation() {
        assertThatThrownBy(() -> new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME, Severity.DO_NOT,
                "reason", Confidence.EXACT, List.of(evidence("t", "id")), true, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidenceTruncated");
    }

    @Test
    void constraintEvidenceRejectsBlankTypeOrId() {
        assertThatThrownBy(() -> new ConstraintEvidence("", "id", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConstraintEvidence("t", " ", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
