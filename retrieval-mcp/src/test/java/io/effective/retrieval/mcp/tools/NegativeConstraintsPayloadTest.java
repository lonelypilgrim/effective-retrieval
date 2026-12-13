package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 — exact field-fidelity of the shared MCP {@link NegativeConstraintsPayload} mapping: a null
 * block maps to null (the tool then OMITS the field); a clean block maps to {@code clean:true} + empty
 * constraints; a populated block maps every field (code/severity/confidence/evidence rows incl. detail) 1:1.
 */
class NegativeConstraintsPayloadTest {

    @Test
    void nullBlockMapsToNull() {
        assertThat(NegativeConstraintsPayload.toPayload((NegativeConstraintsBlock) null)).isNull();
        // I-2: the view overload (used by describe_artifact_structure) also maps a null view to null.
        assertThat(NegativeConstraintsPayload.toPayload(
                (io.effective.retrieval.core.api.model.structure.NegativeConstraintsView) null)).isNull();
    }

    @Test
    void cleanBlockMapsCleanTrueAndEmptyConstraints() {
        Map<String, Object> payload = NegativeConstraintsPayload.toPayload(
                new NegativeConstraintsBlock(true, List.of(), false, 0, null,
                        List.of(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE)));
        assertThat(payload.get("clean")).isEqualTo(true);
        assertThat(payload.get("constraints")).isEqualTo(List.of());
        assertThat(payload.get("truncated")).isEqualTo(false);
        assertThat(payload.get("omittedCount")).isEqualTo(0);
        assertThat(payload.get("followupHandle")).isNull();
        assertThat(payload.get("configWarnings"))
                .isEqualTo(List.of(NegativeConstraintCodes.CONFIG_UNKNOWN_RULE));
    }

    @Test
    void populatedBlockMapsEveryFieldOneToOne() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME,
                Severity.DO_NOT, "the reason", Confidence.EXACT,
                List.of(new ConstraintEvidence("mybatis.statement", "mybatis.statement:s", "S.xml", 42,
                        "statementId=s")), false, 0);
        Map<String, Object> payload = NegativeConstraintsPayload.toPayload(
                new NegativeConstraintsBlock(false, List.of(constraint), false, 0, null, List.of()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> constraints = (List<Map<String, Object>>) payload.get("constraints");
        assertThat(constraints).hasSize(1);
        Map<String, Object> c = constraints.get(0);
        assertThat(c.get("code")).isEqualTo(NegativeConstraintCodes.DO_NOT_RENAME);
        assertThat(c.get("severity")).isEqualTo("DO_NOT");
        assertThat(c.get("reason")).isEqualTo("the reason");
        assertThat(c.get("confidence")).isEqualTo("EXACT");
        assertThat(c.get("evidenceTruncated")).isEqualTo(false);
        assertThat(c.get("evidenceOmittedCount")).isEqualTo(0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) c.get("evidence");
        assertThat(evidence).hasSize(1);
        Map<String, Object> e = evidence.get(0);
        assertThat(e.get("type")).isEqualTo("mybatis.statement");
        assertThat(e.get("id")).isEqualTo("mybatis.statement:s");
        assertThat(e.get("file")).isEqualTo("S.xml");
        assertThat(e.get("line")).isEqualTo(42);
        assertThat(e.get("detail")).isEqualTo("statementId=s");
    }

    @Test
    void evidenceWithoutDetailOmitsTheDetailKey() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_MOVE_CLASS,
                Severity.DO_NOT, "r", Confidence.EXACT,
                List.of(new ConstraintEvidence("spring.bean", "spring.bean:b", "b.xml", 1, null)), false, 0);
        Map<String, Object> payload = NegativeConstraintsPayload.toPayload(
                new NegativeConstraintsBlock(false, List.of(constraint), false, 0, null, List.of()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> constraints = (List<Map<String, Object>>) payload.get("constraints");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) constraints.get(0).get("evidence");
        assertThat(evidence.get(0)).doesNotContainKey("detail");
        // file/line are still present (even if they were null) — only the optional detail is conditional.
        assertThat(evidence.get(0)).containsKeys("type", "id", "file", "line");
    }

    @Test
    void viewOverloadOmitsNullDetailIdenticallyToTheBlockOverload() {
        // I-2: describe_artifact_structure maps a core-api NegativeConstraintsView through the SAME shared
        // mapper; a null-detail evidence row must produce a byte-identical shape to the block (fix-context)
        // mapper, with the detail key OMITTED on BOTH (cross-tool key-shape parity, SC-003).
        NegativeConstraint blockConstraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_MOVE_CLASS,
                Severity.DO_NOT, "r", Confidence.EXACT,
                List.of(new ConstraintEvidence("spring.bean", "spring.bean:b", "b.xml", 1, null)), false, 0);
        Map<String, Object> fromBlock = NegativeConstraintsPayload.toPayload(
                new NegativeConstraintsBlock(false, List.of(blockConstraint), false, 0, null, List.of()));

        var view = new io.effective.retrieval.core.api.model.structure.NegativeConstraintsView(false,
                List.of(new io.effective.retrieval.core.api.model.structure.NegativeConstraintsView.Constraint(
                        NegativeConstraintCodes.DO_NOT_MOVE_CLASS, "DO_NOT", "r", "EXACT",
                        List.of(new io.effective.retrieval.core.api.model.structure.NegativeConstraintsView.Evidence(
                                "spring.bean", "spring.bean:b", "b.xml", 1, null)),
                        false, 0)),
                false, 0, null, List.of());
        Map<String, Object> fromView = NegativeConstraintsPayload.toPayload(view);

        // Cross-transport key-shape parity: the two payloads are byte-equal Maps; null detail omitted on both.
        assertThat(fromView).isEqualTo(fromBlock);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> viewConstraints = (List<Map<String, Object>>) fromView.get("constraints");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> viewEvidence =
                (List<Map<String, Object>>) viewConstraints.get(0).get("evidence");
        assertThat(viewEvidence.get(0)).doesNotContainKey("detail")
                .containsKeys("type", "id", "file", "line");
    }

    @Test
    void truncatedBlockCarriesFollowupAndOmittedCount() {
        NegativeConstraint constraint = new NegativeConstraint(NegativeConstraintCodes.DO_NOT_RENAME,
                Severity.DO_NOT, "r", Confidence.EXACT,
                List.of(new ConstraintEvidence("t", "id", null, null, null)), false, 0);
        Map<String, Object> payload = NegativeConstraintsPayload.toPayload(
                new NegativeConstraintsBlock(false, List.of(constraint), true, 7, "negativeConstraints@after=x",
                        List.of()));
        assertThat(payload.get("truncated")).isEqualTo(true);
        assertThat(payload.get("omittedCount")).isEqualTo(7);
        assertThat(payload.get("followupHandle")).isEqualTo("negativeConstraints@after=x");
    }
}
