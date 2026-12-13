package io.effective.retrieval.cli.commands;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 — the shared CLI {@link NegativeConstraintsRenderer}: a null block renders nothing; a clean
 * block renders a one-line "clean" marker; a populated block renders each constraint's code/severity/
 * confidence/reason + every evidence row (type/id/file:line/detail), the truncation marker, the followup,
 * and the configWarnings.
 */
class NegativeConstraintsRendererTest {

    private static String render(NegativeConstraintsBlock block) {
        StringBuilder out = new StringBuilder();
        NegativeConstraintsRenderer.render(out, block);
        return out.toString();
    }

    @Test
    void nullBlockRendersNothing() {
        assertThat(render(null)).isEmpty();
    }

    @Test
    void cleanBlockRendersCleanMarker() {
        String out = render(new NegativeConstraintsBlock(true, List.of(), false, 0, null, List.of()));
        assertThat(out).contains("negativeConstraints").contains("clean - no hazards");
    }

    @Test
    void populatedBlockRendersEveryConstraintAndEvidenceField() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME,
                Severity.DO_NOT, "rename breaks the binding", Confidence.EXACT,
                List.of(new ConstraintEvidence("mybatis.statement", "mybatis.statement:s", "S.xml", 42,
                        "statementId=s")), false, 0);
        String out = render(new NegativeConstraintsBlock(false, List.of(constraint), false, 0, null, List.of()));
        assertThat(out)
                .contains(NegativeConstraintCodes.DO_NOT_RENAME)
                .contains("DO_NOT")
                .contains("EXACT")
                .contains("rename breaks the binding")
                .contains("mybatis.statement:s")
                .contains("S.xml:42")
                .contains("statementId=s");
    }

    @Test
    void truncatedBlockRendersTruncationMarkerAndFollowup() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME,
                Severity.DO_NOT, "r", Confidence.EXACT,
                List.of(new ConstraintEvidence("t", "id", null, null, null)), false, 0);
        String out = render(new NegativeConstraintsBlock(false, List.of(constraint), true, 3,
                "negativeConstraints@after=x", List.of()));
        assertThat(out)
                .contains("truncated, 3 omitted")
                .contains("followup: negativeConstraints@after=x");
    }

    @Test
    void configWarningsAreRendered() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_MOVE_CLASS,
                Severity.ADVISORY, "r", Confidence.INFERRED,
                List.of(new ConstraintEvidence("spring.bean", "spring.bean:b", "b.xml", 1, null)), false, 0);
        String out = render(new NegativeConstraintsBlock(false, List.of(constraint), false, 0, null,
                List.of(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE)));
        assertThat(out).contains("configWarnings").contains(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE);
    }

    @Test
    void perConstraintEvidenceTruncationIsRendered() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME,
                Severity.DO_NOT, "r", Confidence.EXACT,
                List.of(new ConstraintEvidence("t", "id", "f.xml", 1, null)), true, 4);
        String out = render(new NegativeConstraintsBlock(false, List.of(constraint), false, 0, null, List.of()));
        assertThat(out).contains("4 more evidence omitted");
    }
}
