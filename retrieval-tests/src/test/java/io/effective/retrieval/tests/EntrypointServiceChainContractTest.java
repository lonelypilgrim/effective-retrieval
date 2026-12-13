package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 262 (T010, US4 / FR-008, design §5.1.1) — the CHAIN-EQUALITY contract: the service-route kind's
 * 2-hop {@code handlerLinkChain} terminal MUST EQUAL the service kind's own (only) terminal link type
 * ({@code entrypoint.profile.service.handled_by}). The controller chain embeds the service's terminal link;
 * if a future edit changes the service terminal without updating the route chain, the 2-hop walk would
 * silently break (route reaches the service but finds no terminal). This test makes that impossible.
 */
class EntrypointServiceChainContractTest {

    private static final String SERVICE_TERMINAL = "entrypoint.profile.service.handled_by";

    private EntrypointKindRegistry registry() {
        return EntrypointKindRegistry.build(List.of(new EntrypointXmlRetrievalPlugin()));
    }

    @Test
    void serviceRouteChainTerminalEqualsServiceKindTerminal() {
        EntrypointKindRegistry registry = registry();

        List<String> routeChain = registry.handlerChain("entrypoint.profile.service_route");
        List<String> serviceChain = registry.handlerChain("entrypoint.profile.service");

        // The route chain's LAST link == the service chain's first (only) link == the service terminal.
        String routeTerminal = routeChain.get(routeChain.size() - 1);
        String serviceTerminal = serviceChain.get(0);
        assertThat(routeTerminal).isEqualTo(serviceTerminal).isEqualTo(SERVICE_TERMINAL);
    }

    @Test
    void serviceRouteChainIsTwoHopJoinThenServiceTerminal() {
        EntrypointKindRegistry registry = registry();

        assertThat(registry.handlerChain("entrypoint.profile.service_route")).containsExactly(
                "entrypoint.profile.service_route.invokes_service",
                "entrypoint.profile.service.handled_by");
        assertThat(registry.handlerChain("entrypoint.profile.service")).containsExactly(SERVICE_TERMINAL);
    }

    @Test
    void allThreeKindsAreRegisteredAsEntrypointsWithFanout() {
        EntrypointKindRegistry registry = registry();

        assertThat(registry.isEntrypointKind("entrypoint.profile")).isTrue();
        assertThat(registry.isEntrypointKind("entrypoint.profile.service")).isTrue();
        assertThat(registry.isEntrypointKind("entrypoint.profile.service_route")).isTrue();
        assertThat(registry.fansOut("entrypoint.profile")).isTrue();
        assertThat(registry.fansOut("entrypoint.profile.service")).isTrue();
        assertThat(registry.fansOut("entrypoint.profile.service_route")).isTrue();
        // 261 byte-identical: the direct route is still single-hop.
        assertThat(registry.handlerChain("entrypoint.profile"))
                .containsExactly("entrypoint.profile.handled_by");
    }
}
