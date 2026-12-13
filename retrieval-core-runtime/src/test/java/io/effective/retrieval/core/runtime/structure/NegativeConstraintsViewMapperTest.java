package io.effective.retrieval.core.runtime.structure;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structure.NegativeConstraintsView;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 — {@link NegativeConstraintsViewMapper}: a faithful 1:1 projection of the core-runtime block to
 * the core-api {@link NegativeConstraintsView} (so core-api need not depend on core-runtime). Null in → null
 * out; every field + ordering preserved; enums stringified.
 */
class NegativeConstraintsViewMapperTest {

    @Test
    void nullBlockMapsToNullView() {
        assertThat(NegativeConstraintsViewMapper.toView(null)).isNull();
    }

    @Test
    void cleanBlockMapsToCleanView() {
        NegativeConstraintsView view = NegativeConstraintsViewMapper.toView(
                new NegativeConstraintsBlock(true, List.of(), false, 0, null,
                        List.of(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE)));
        assertThat(view.clean()).isTrue();
        assertThat(view.constraints()).isEmpty();
        assertThat(view.configWarnings()).containsExactly(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE);
    }

    @Test
    void everyFieldIsProjectedAndEnumsAreStringified() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME,
                Severity.DO_NOT, "reason", Confidence.MANUAL,
                List.of(new ConstraintEvidence("mybatis.statement", "id1", "f.xml", 7, "statementId=x")),
                true, 2);
        NegativeConstraintsView view = NegativeConstraintsViewMapper.toView(
                new NegativeConstraintsBlock(false, List.of(constraint), true, 4,
                        "negativeConstraints@after=z", List.of()));

        assertThat(view.truncated()).isTrue();
        assertThat(view.omittedCount()).isEqualTo(4);
        assertThat(view.followupHandle()).isEqualTo("negativeConstraints@after=z");

        NegativeConstraintsView.Constraint c = view.constraints().get(0);
        assertThat(c.code()).isEqualTo(NegativeConstraintCodes.DO_NOT_RENAME);
        assertThat(c.severity()).isEqualTo("DO_NOT");
        assertThat(c.reason()).isEqualTo("reason");
        assertThat(c.confidence()).isEqualTo("MANUAL");
        assertThat(c.evidenceTruncated()).isTrue();
        assertThat(c.evidenceOmittedCount()).isEqualTo(2);

        NegativeConstraintsView.Evidence e = c.evidence().get(0);
        assertThat(e.type()).isEqualTo("mybatis.statement");
        assertThat(e.id()).isEqualTo("id1");
        assertThat(e.file()).isEqualTo("f.xml");
        assertThat(e.line()).isEqualTo(7);
        assertThat(e.detail()).isEqualTo("statementId=x");
    }

    @Test
    void multiConstraintOrderIsPreserved() {
        NegativeConstraint a = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION,
                Severity.DO_NOT, "r", Confidence.EXACT,
                List.of(new ConstraintEvidence("changeset.creates_table", "c", null, null, null)), false, 0);
        NegativeConstraint b = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME,
                Severity.DO_NOT, "r", Confidence.EXACT,
                List.of(new ConstraintEvidence("mybatis.statement", "m", null, null, null)), false, 0);
        NegativeConstraintsView view = NegativeConstraintsViewMapper.toView(
                new NegativeConstraintsBlock(false, List.of(a, b), false, 0, null, List.of()));
        assertThat(view.constraints()).extracting(NegativeConstraintsView.Constraint::code)
                .containsExactly(NegativeConstraintCodes.DO_NOT_EDIT_TABLE_WITHOUT_MIGRATION,
                        NegativeConstraintCodes.DO_NOT_RENAME);
    }
}
