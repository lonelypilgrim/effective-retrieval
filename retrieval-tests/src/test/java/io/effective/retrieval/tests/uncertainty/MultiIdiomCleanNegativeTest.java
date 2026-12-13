package io.effective.retrieval.tests.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T038, SC-006) — the feature fires on ≥2 distinct idioms (a plain {@code java.method} HEURISTIC
 * call graph AND a declaring-class-fallback / {@code candidateCount>1} idiom), AND a corpus that resolves
 * everything EXACTLY yields a CLEAN block on all in-scope surfaces (no fabricated doubt — the clean-negative).
 */
class MultiIdiomCleanNegativeTest {

    private static FixContextPacket fixContext(GraphSnapshot snapshot, String subject) {
        return new FixContextReadModel().assemble(snapshot, subject);
    }

    private static io.effective.retrieval.core.api.model.structure.UncertaintyView describe(
            GraphSnapshot snapshot, String subject) {
        return new ArtifactStructureService(new StructureProviderRegistry(List.of()))
                .describe(snapshot, StructureRequest.of(subject), List.of()).uncertainty();
    }

    @Test
    void idiomOnePlainHeuristicCallGraphFires() {
        String subject = "java.method:com.acme.Plain#m()";
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.builder()
                .add(subject, "java.method", "m")
                .add("java.method:com.acme.Caller#c()", "java.method", "c")
                .calls("java.method:com.acme.Caller#c()", subject, Confidence.HEURISTIC)
                .build();
        FixContextPacket packet = fixContext(snapshot, subject);
        assertThat(packet.uncertaintyBlock().clean()).isFalse();
        assertThat(packet.uncertaintyBlock().heuristicLinkCount()).isEqualTo(1);
        assertThat(packet.uncertaintyBlock().unpinnedCalls()).isEmpty();
    }

    @Test
    void idiomTwoDeclaringClassFallbackFires() {
        String subject = "java.method:com.acme.Dispatch#d()";
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.builder()
                .add(subject, "java.method", "d")
                .add("java.class:com.acme.Base", "java.class", "Base")
                .fallbackCall(subject, "java.class:com.acme.Base", Confidence.HEURISTIC, 4)
                .build();
        FixContextPacket packet = fixContext(snapshot, subject);
        assertThat(packet.uncertaintyBlock().clean()).isFalse();
        assertThat(packet.uncertaintyBlock().unpinnedCalls()).hasSize(1);
        assertThat(packet.uncertaintyBlock().unpinnedCalls().get(0).candidateCount()).isEqualTo(4);
    }

    @Test
    void everythingExactYieldsCleanBlockOnBothSurfaces() {
        GraphSnapshot snapshot = UncertaintyCrossModuleFixtures.allExact();
        String subject = UncertaintyCrossModuleFixtures.SUBJECT;
        // fix-context: clean.
        assertThat(fixContext(snapshot, subject).uncertaintyBlock().clean()).isTrue();
        // describe: clean (present, not fabricated).
        var view = describe(snapshot, subject);
        assertThat(view).isNotNull();
        assertThat(view.clean()).isTrue();
        assertThat(view.heuristicLinkCount()).isZero();
        assertThat(view.unpinnedCalls()).isEmpty();
        assertThat(view.note()).isNull();
    }
}
