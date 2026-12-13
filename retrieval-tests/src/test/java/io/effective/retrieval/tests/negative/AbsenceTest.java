package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T038, FR-017/SC-008) — block ABSENCE on a non-resolving subject: describe not-found
 * ({@code artifact == null}) → block absent; fix-context non-ok status → block absent. The existing error
 * envelope is unchanged.
 */
class AbsenceTest {

    @Test
    void describeNotFoundOmitsTheBlock() {
        // a not-found ArtifactStructure has artifact == null and a null negativeConstraints view.
        ArtifactStructure notFound = new ArtifactStructure("g", null, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), Confidence.INFERRED);
        assertThat(notFound.negativeConstraints()).isNull();
        Map<String, Object> payload = DescribeArtifactStructureTool.toPayload(notFound);
        assertThat(payload).doesNotContainKey("negativeConstraints");
    }

    @Test
    void fixContextNonOkStatusOmitsTheBlock() {
        FixContextPacket notIndexed = new FixContextPacket(
                FixContextPacket.STATUS_NOT_INDEXED, null,
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                null, false,
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.Uncertainty(0, 0, 0, 0), null,
                FixContextPacket.NOT_INDEXED_HINT, FixContextPacket.CrossModule.EMPTY, null, null);
        assertThat(notIndexed.negativeConstraints()).isNull();
        assertThat(notIndexed.uncertaintyBlock()).isNull();
        Map<String, Object> payload = AssembleFixContextTool.toPayload(notIndexed);
        assertThat(payload).doesNotContainKey("negativeConstraints");
        // C-1 (167 remediation): the error envelope OMITS uncertainty (FR-008/FR-017) — it is NOT in the
        // schema's top-level required, so a served error envelope still validates.
        assertThat(payload).doesNotContainKey("uncertainty");
        // the existing error envelope (status + recoveryHint) is unchanged.
        assertThat(payload.get("status")).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    @Test
    void fixContextUnsupportedKindOmitsTheUncertaintyBlock() {
        // C-1 (167 remediation): the unsupported-subject-kind envelope ALSO omits uncertainty.
        FixContextPacket unsupported = new FixContextPacket(
                FixContextPacket.STATUS_UNSUPPORTED_KIND, null,
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                new FixContextPacket.NeighborList(List.of(), false, 0, null),
                null, false,
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.FileList(List.of(), false, 0, null),
                new FixContextPacket.Uncertainty(0, 0, 0, 0), null,
                FixContextPacket.UNSUPPORTED_KIND_HINT, FixContextPacket.CrossModule.EMPTY, null, null);
        assertThat(unsupported.uncertaintyBlock()).isNull();
        Map<String, Object> payload = AssembleFixContextTool.toPayload(unsupported);
        assertThat(payload).doesNotContainKey("uncertainty");
        assertThat(payload.get("status")).isEqualTo(FixContextPacket.STATUS_UNSUPPORTED_KIND);
    }

    @Test
    void describeResolvedSubjectIncludesACleanBlock() {
        ArtifactStructure resolved = new ArtifactStructure("g", null, List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), Confidence.EXACT)
                .withNegativeConstraints(new io.effective.retrieval.core.api.model.structure
                        .NegativeConstraintsView(true, List.of(), false, 0, null, List.of()));
        Map<String, Object> payload = DescribeArtifactStructureTool.toPayload(resolved);
        assertThat(payload).containsKey("negativeConstraints");
        @SuppressWarnings("unchecked")
        Map<String, Object> negative = (Map<String, Object>) payload.get("negativeConstraints");
        assertThat(negative.get("clean")).isEqualTo(true);
    }
}
