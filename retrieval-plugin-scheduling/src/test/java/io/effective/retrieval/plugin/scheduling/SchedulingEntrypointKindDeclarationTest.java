package io.effective.retrieval.plugin.scheduling;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T018 / FR-005) — the scheduling plugin owns BOTH scheduling entrypoint kinds
 * ({@code scheduling.scheduled_method} + {@code scheduling.quartz_job}), each declaring the single-hop
 * {@code [scheduling.runs]} handler chain (replacing the old prefix-match special case — L-2).
 */
class SchedulingEntrypointKindDeclarationTest {

    @Test
    void declaresBothSchedulingKindsWithRunsChain() {
        List<EntrypointKindDeclaration> declarations = new SchedulingRetrievalPlugin().entrypointKinds();
        assertThat(declarations).containsExactly(
                new EntrypointKindDeclaration("scheduling.scheduled_method", List.of("scheduling.runs")),
                new EntrypointKindDeclaration("scheduling.quartz_job", List.of("scheduling.runs")));
        assertThat(declarations).allSatisfy(d ->
                assertThat(d.handlerLinkChain()).containsExactly(SchedulingLinkExtractor.LINK_TYPE));
    }
}
