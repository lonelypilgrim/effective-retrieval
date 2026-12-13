package io.effective.retrieval.cli;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 (FR-016) — the CLI facade's {@code assembleFixContext} overloads degrade to the not-indexed
 * envelope over an unbound embedded service and never throw; the explicit-null projectRoot overload delegates
 * to the active-binding path (no NPE), so both surfaces share the one shared service contract.
 */
class RetrievalCliFacadeFixContextTest {

    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    @Test
    void unboundFacadeReturnsNotIndexedForBothOverloads() {
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService());

        FixContextPacket active = facade.assembleFixContext(SUBJECT);
        FixContextPacket nullRoot = facade.assembleFixContext(SUBJECT, null);

        assertThat(active.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
        assertThat(nullRoot.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
        assertThat(active).isEqualTo(nullRoot);
    }
}
