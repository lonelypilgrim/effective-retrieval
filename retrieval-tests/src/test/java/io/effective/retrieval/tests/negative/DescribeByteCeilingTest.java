package io.effective.retrieval.tests.negative;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.structure.NegativeConstraintsView;
import io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.RawConstraint;
import io.effective.retrieval.core.runtime.negative.Severity;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T034, I1/R6/SC-006) — the describe-side 64 KiB BYTE-CEILING. Serialize an OVER-CAP (50×10)
 * block embedded in the {@code describe_artifact_structure} MCP payload with an equivalently-configured
 * Jackson mapper; assert it stays under 65536 bytes AND is truncation-marked. DISTINCT from the 256 KiB
 * FixContext ceiling (T036).
 */
class DescribeByteCeilingTest {

    static final int DESCRIBE_CEILING = 65536;

    /** Build an over-cap block: 60 single-binding constraints (→ capped to 50 + truncated). */
    static NegativeConstraintsBlock overCapBlock() {
        GraphSnapshot snapshot = new GraphSnapshotStore().build("g", "g",
                List.of(new Artifact("java.class:Subject", "java.class", "root", "Subject", "Subject",
                        "Subject", "Subject", "Subject.java", Map.of(), "test", "g",
                        List.of(new Evidence("test", "Subject.java", 1, 1, "s", "f", Confidence.EXACT)))),
                List.of());
        Artifact subject = snapshot.artifact("java.class:Subject").orElseThrow();
        // R6/I3: the 50/10 caps are justified against the SMALLER 64 KiB ceiling using REALISTIC short
        // id/path/line evidence rows (not pathological ids). 60 constraints → capped to 50 + truncated; each
        // with 12 bindings → 10 evidence + per-constraint truncation.
        List<RawConstraint> raws = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            List<RawConstraint.Fact> facts = new ArrayList<>();
            for (int j = 0; j < 12; j++) {
                String id = String.format("changeset.creates_table:cs%02d::a%02d", i, j);
                facts.add(new RawConstraint.Fact(new ConstraintEvidence("changeset.creates_table", id,
                        "db/changelog.xml", j + 1, "createTable=t" + i), Confidence.EXACT));
            }
            raws.add(new RawConstraint("negative.do_not_edit_table_without_migration", Severity.DO_NOT,
                    "This table is defined by a Liquibase changeset; schema edits must go through a NEW "
                            + "changeset, not a hand edit.", facts));
        }
        return new NegativeConstraintsReadModel(List.of(stub(raws)))
                .compose(snapshot, subject, NegativeConstraintsConfig.DEFAULT, null, null);
    }

    private static io.effective.retrieval.core.runtime.negative.NegativeConstraintRule stub(
            List<RawConstraint> raws) {
        return new io.effective.retrieval.core.runtime.negative.NegativeConstraintRule() {
            @Override
            public String code() {
                return "negative.do_not_edit_table_without_migration";
            }

            @Override
            public boolean appliesTo(Artifact subject) {
                return true;
            }

            @Override
            public List<RawConstraint> evaluate(GraphSnapshot snapshot, Artifact subject,
                                                NegativeConstraintsConfig config, List<String> diagnostics) {
                return raws;
            }
        };
    }

    static NegativeConstraintsView toView(NegativeConstraintsBlock block) {
        List<NegativeConstraintsView.Constraint> constraints = new ArrayList<>();
        for (NegativeConstraint c : block.constraints()) {
            List<NegativeConstraintsView.Evidence> ev = new ArrayList<>();
            for (ConstraintEvidence e : c.evidence()) {
                ev.add(new NegativeConstraintsView.Evidence(e.type(), e.id(), e.file(), e.line(), e.detail()));
            }
            constraints.add(new NegativeConstraintsView.Constraint(c.code(), c.severity().name(), c.reason(),
                    c.confidence().name(), ev, c.evidenceTruncated(), c.evidenceOmittedCount()));
        }
        return new NegativeConstraintsView(block.clean(), constraints, block.truncated(),
                block.omittedCount(), block.followupHandle(), block.configWarnings());
    }

    @Test
    void overCapBlockSerializedInDescribeEnvelopeStaysUnder64KiBAndIsTruncated() throws Exception {
        NegativeConstraintsBlock block = overCapBlock();
        // sanity: the cap(s) engaged — the constraint count is bounded by the 50 count-cap (and may be lower
        // if the byte budget trimmed further), and the block is truncation-marked.
        assertThat(block.constraints().size())
                .isLessThanOrEqualTo(NegativeConstraintsReadModel.MAX_CONSTRAINTS);
        assertThat(block.truncated()).isTrue();
        assertThat(block.omittedCount()).isGreaterThanOrEqualTo(10);
        assertThat(block.constraints().get(0).evidenceTruncated()).isTrue();
        assertThat(block.constraints().get(0).evidence())
                .hasSize(NegativeConstraintsReadModel.MAX_EVIDENCE);

        io.effective.retrieval.core.api.model.structure.ArtifactStructure structure =
                new io.effective.retrieval.core.api.model.structure.ArtifactStructure(
                        "g", null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                        Confidence.EXACT)
                        .withNegativeConstraints(toView(block));

        Map<String, Object> payload = DescribeArtifactStructureTool.toPayload(structure);
        // Same default Jackson config as the describe surface measures with.
        byte[] bytes = new ObjectMapper().writeValueAsBytes(payload);
        assertThat(bytes.length).isLessThan(DESCRIBE_CEILING);

        @SuppressWarnings("unchecked")
        Map<String, Object> negative = (Map<String, Object>) payload.get("negativeConstraints");
        assertThat(negative).isNotNull();
        assertThat(negative.get("truncated")).isEqualTo(true);
    }
}
