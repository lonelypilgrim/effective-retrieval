package io.effective.retrieval.tests.uncertainty;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T033, US3, FR-008) — {@code describe_artifact_structure} carries the full {@link UncertaintyView}
 * on {@link ArtifactStructure}: a mixed-confidence subject → populated view; an only-EXACT subject →
 * {@code clean:true} (present); an unresolved subject → view ABSENT.
 */
class DescribeUncertaintyAttachmentTest {

    private static ArtifactStructure describe(GraphSnapshot snapshot, String id) {
        return new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(id), List.of());
    }

    @Test
    void mixedConfidenceSubjectCarriesPopulatedView() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.mixedConfidence();
        UncertaintyView view = describe(snapshot, UncertaintyCrossModuleFixtures.SUBJECT).uncertainty();
        assertThat(view).isNotNull();
        assertThat(view.clean()).isFalse();
        // 1 HEURISTIC caller + 1 HEURISTIC declaring-class-fallback callee = 2 heuristic links.
        assertThat(view.heuristicLinkCount()).isEqualTo(2);
        assertThat(view.inferredLinkCount()).isEqualTo(1);
        assertThat(view.unpinnedCalls()).hasSize(1);
        assertThat(view.unpinnedCalls().get(0).candidateCount()).isEqualTo(3);
        assertThat(view.note()).isEqualTo("heuristic links present — consider validate_refactoring");
    }

    @Test
    void onlyExactSubjectCarriesCleanView() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.allExact();
        UncertaintyView view = describe(snapshot, UncertaintyCrossModuleFixtures.SUBJECT).uncertainty();
        assertThat(view).isNotNull();
        assertThat(view.clean()).isTrue();
        assertThat(view.heuristicLinkCount()).isZero();
        assertThat(view.unpinnedCalls()).isEmpty();
        assertThat(view.note()).isNull();
    }

    @Test
    void unresolvedSubjectHasNoView() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.allExact();
        ArtifactStructure structure = describe(snapshot, "java.method:com.acme.DoesNotExist#nope()");
        assertThat(structure.artifact()).as("the subject did not resolve").isNull();
        assertThat(structure.uncertainty()).as("absent on an unresolved subject (FR-008)").isNull();
    }
}
