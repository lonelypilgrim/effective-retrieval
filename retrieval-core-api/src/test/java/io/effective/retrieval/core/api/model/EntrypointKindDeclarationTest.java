package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T005 / D1, INV-D1/INV-D2) — the additive core-api SDK declaration record. A single-link
 * declaration, a two-link (web) chain, and a SELF (empty chain) declaration construct correctly; a
 * null/blank {@code entrypointKind} is rejected; the {@code handlerLinkChain} is null-safe + immutable +
 * rejects null elements; {@code isSelf()} ⇔ empty chain. (Format-only namespaced/non-blank link
 * validation is the registry's job — H-3 — not this record's.)
 */
class EntrypointKindDeclarationTest {

    @Test
    void singleLinkDeclarationConstructs() {
        EntrypointKindDeclaration decl =
                new EntrypointKindDeclaration("spring.endpoint", List.of("spring.endpoint.handled_by"));
        assertThat(decl.entrypointKind()).isEqualTo("spring.endpoint");
        assertThat(decl.handlerLinkChain()).containsExactly("spring.endpoint.handled_by");
        assertThat(decl.isSelf()).isFalse();
    }

    @Test
    void twoLinkWebChainConstructsInOrder() {
        EntrypointKindDeclaration decl =
                new EntrypointKindDeclaration("web.mapping", List.of("web.routes_to", "web.handled_by"));
        assertThat(decl.handlerLinkChain()).containsExactly("web.routes_to", "web.handled_by");
        assertThat(decl.isSelf()).isFalse();
    }

    @Test
    void emptyChainIsSelf() {
        EntrypointKindDeclaration decl = new EntrypointKindDeclaration("entrypoint.annotated", List.of());
        assertThat(decl.handlerLinkChain()).isEmpty();
        assertThat(decl.isSelf()).isTrue();
    }

    @Test
    void nullChainBecomesEmptySelf() {
        EntrypointKindDeclaration decl = new EntrypointKindDeclaration("entrypoint.annotated", null);
        assertThat(decl.handlerLinkChain()).isEmpty();
        assertThat(decl.isSelf()).isTrue();
    }

    @Test
    void nullEntrypointKindRejected() {
        assertThatThrownBy(() -> new EntrypointKindDeclaration(null, List.of()))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void blankEntrypointKindRejected() {
        assertThatThrownBy(() -> new EntrypointKindDeclaration("   ", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void handlerLinkChainIsImmutable() {
        EntrypointKindDeclaration decl =
                new EntrypointKindDeclaration("spring.endpoint", List.of("spring.endpoint.handled_by"));
        assertThatThrownBy(() -> decl.handlerLinkChain().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void defensiveCopyIsolatesMutationOfTheSourceList() {
        List<String> source = new ArrayList<>(List.of("a.b"));
        EntrypointKindDeclaration decl = new EntrypointKindDeclaration("k.x", source);
        source.add("c.d");
        assertThat(decl.handlerLinkChain()).containsExactly("a.b");
    }

    @Test
    void nullChainElementRejected() {
        List<String> withNull = Arrays.asList("a.b", null);
        assertThatThrownBy(() -> new EntrypointKindDeclaration("k.x", withNull))
                .isInstanceOf(NullPointerException.class);
    }
}
