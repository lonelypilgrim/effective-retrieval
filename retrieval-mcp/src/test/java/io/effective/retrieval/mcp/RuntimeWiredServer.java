package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;

/**
 * Test-side bridge to the PRODUCTION wiring ({@code McpRetrievalFacade.withRuntimeFactory} plus
 * {@code McpServerMain.gatewayForTier}), for tests in other packages. Both seams are package-private, and
 * widening them for tests would put a test concern on the server's API.
 */
public record RuntimeWiredServer(McpRetrievalFacade facade, McpToolGateway gateway) {

    /** The full (Advanced) tier, wired exactly as {@code gatewayWithRuntimeFactory(factory, true)} wires it. */
    public static RuntimeWiredServer advanced(RetrievalRuntimeFactory factory) {
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory);
        return new RuntimeWiredServer(facade, McpServerMain.gatewayForTier(true, facade, factory));
    }
}
