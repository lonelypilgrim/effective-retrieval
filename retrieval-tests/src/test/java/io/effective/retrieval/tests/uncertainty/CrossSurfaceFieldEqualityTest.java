package io.effective.retrieval.tests.uncertainty;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyLink;
import io.effective.retrieval.core.runtime.uncertainty.UnpinnedCall;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T034, US3, C-1) — cross-SURFACE FIELD-EQUALITY (the 166 {@code McpCliParityTest} analogue): the
 * fix-context block and the describe view, both over the SAME {@code calls}-neighborhood subject, carry the
 * SAME shared-block shape (counts + enumerated rows + ordering). This is field-equality, NOT a served-payload
 * byte comparison (MCP-JSON ≠ CLI-TEXT, C-1).
 */
class CrossSurfaceFieldEqualityTest {

    /** A kind-agnostic projection of the shared block/view shape for cross-surface comparison. */
    private record Shape(boolean clean, int heuristicLinkCount, int inferredLinkCount,
                         int interfaceDispatchCount, List<String> heuristicRows, List<String> unpinnedRows,
                         boolean truncated, int omittedCount, String followupHandle, String note) {
    }

    private static Shape fromBlock(UncertaintyBlock b) {
        return new Shape(b.clean(), b.heuristicLinkCount(), b.inferredLinkCount(), b.interfaceDispatchCount(),
                b.heuristicLinks().stream().map(l -> l.from() + "|" + l.to() + "|" + l.reason()).toList(),
                b.unpinnedCalls().stream().map(u -> u.from() + "|" + u.to() + "|" + u.reason() + "|"
                        + u.candidateCount()).toList(),
                b.truncated(), b.omittedCount(), b.followupHandle(), b.note());
    }

    private static Shape fromView(UncertaintyView v) {
        return new Shape(v.clean(), v.heuristicLinkCount(), v.inferredLinkCount(), v.interfaceDispatchCount(),
                v.heuristicLinks().stream().map(l -> l.from() + "|" + l.to() + "|" + l.reason()).toList(),
                v.unpinnedCalls().stream().map(u -> u.from() + "|" + u.to() + "|" + u.reason() + "|"
                        + u.candidateCount()).toList(),
                v.truncated(), v.omittedCount(), v.followupHandle(), v.note());
    }

    @Test
    void fixContextBlockAndDescribeViewAreFieldEqualOnTheSameSubject() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.mixedConfidence();
        String subject = UncertaintyCrossModuleFixtures.SUBJECT;

        FixContextPacket packet = new FixContextReadModel().assemble(snapshot, subject);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        Shape fixShape = fromBlock(packet.uncertaintyBlock());

        ArtifactStructure structure = new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(subject), List.of());
        Shape describeShape = fromView(structure.uncertainty());

        // Cross-surface FIELD EQUALITY of the shared block/view (ordering included).
        assertThat(describeShape).isEqualTo(fixShape);
        // Sanity: the shape is the populated one (not a degenerate empty match).
        assertThat(fixShape.heuristicLinkCount()).isEqualTo(2);
        assertThat(fixShape.unpinnedRows()).hasSize(1);
    }

    @Test
    void cleanSubjectIsFieldEqualAcrossSurfaces() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.allExact();
        String subject = UncertaintyCrossModuleFixtures.SUBJECT;
        Shape fixShape = fromBlock(new FixContextReadModel().assemble(snapshot, subject).uncertaintyBlock());
        Shape describeShape = fromView(new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(subject), List.of()).uncertainty());
        assertThat(describeShape).isEqualTo(fixShape);
        assertThat(fixShape.clean()).isTrue();
    }
}
