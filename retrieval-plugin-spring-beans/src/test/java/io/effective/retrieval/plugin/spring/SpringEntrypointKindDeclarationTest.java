package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T016 / FR-005) — the spring-beans plugin owns the {@code spring.endpoint} entrypoint kind
 * and declares its single-hop {@code spring.endpoint.handled_by} handler chain.
 */
class SpringEntrypointKindDeclarationTest {

    @Test
    void declaresSpringEndpointWithHandledByChain() {
        List<EntrypointKindDeclaration> declarations =
                new SpringBeansRetrievalPlugin().entrypointKinds();
        assertThat(declarations).containsExactly(
                new EntrypointKindDeclaration("spring.endpoint", List.of("spring.endpoint.handled_by")));
        assertThat(declarations.get(0).handlerLinkChain())
                .containsExactly(SpringEndpointLinkExtractor.LINK_TYPE);
    }
}
