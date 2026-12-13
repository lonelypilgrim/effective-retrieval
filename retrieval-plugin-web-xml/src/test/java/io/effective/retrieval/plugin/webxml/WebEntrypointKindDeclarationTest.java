package io.effective.retrieval.plugin.webxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T017 / FR-005, D2) — the web-xml plugin owns the {@code web.mapping} entrypoint kind and
 * declares its TWO-HOP {@code [web.routes_to, web.handled_by]} handler chain (the verified web case that
 * drove the ordered List&lt;String&gt; chain design).
 */
class WebEntrypointKindDeclarationTest {

    @Test
    void declaresWebMappingWithTwoHopChain() {
        List<EntrypointKindDeclaration> declarations = new WebXmlRetrievalPlugin().entrypointKinds();
        assertThat(declarations).containsExactly(new EntrypointKindDeclaration("web.mapping",
                List.of("web.routes_to", "web.handled_by")));
        assertThat(declarations.get(0).handlerLinkChain())
                .containsExactly(WebRoutesToLinkExtractor.LINK_TYPE, WebHandledByLinkExtractor.LINK_TYPE);
    }
}
