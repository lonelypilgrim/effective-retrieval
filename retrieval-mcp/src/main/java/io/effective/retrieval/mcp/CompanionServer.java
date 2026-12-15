package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Private stdio entrypoint for the opt-in companion. No changes to either standard tool tier. */
public final class CompanionServer {
    private static final String SCHEMA = "mcp/companion/incoming.schema.json";
    private static final Map<String, Object> REFUSED = Map.of("status", "unavailable");

    private CompanionServer() {}

    public static void main(String[] args) {
        int exit = McpServerMain.serve(System.in, System.out, System.err, gateway());
        if (exit != 0) System.exit(exit);
    }

    static McpToolGateway gateway() {
        var factory = RetrievalRuntimeFactory.localDefault();
        var facade = McpServerMain.defaultFacade(System::getenv, System.err, factory);
        var gateway = McpServerMain.gatewayForTier(true, facade, factory);
        var descriptor = new PluginToolDescriptor("incoming_evidence",
                "Internal bounded incoming evidence for the selected publication.", SCHEMA, SCHEMA,
                8 * 1024 * 1024, "FAST", List.of(), List.of(), "SUPPORTED", "");
        if (gateway.descriptorFor(descriptor.name()).isPresent()) throw new IllegalStateException(descriptor.name());
        gateway.register(descriptor, args -> read(facade, args));
        return gateway;
    }

    private static Map<String, Object> read(McpRetrievalFacade facade, Map<String, Object> args) {
        boolean inventory = "inventory".equals(args.get("relation"));
        if (!Set.of("rootHash", "generation", "ids", "relation").containsAll(args.keySet())
                || !(args.get("rootHash") instanceof String root) || !root.matches("[0-9a-f]{64}")
                || !(args.get("generation") instanceof String gen) || gen.isBlank() || gen.length() > 256
                || !(args.get("ids") instanceof List<?> ids) || ids.isEmpty() != inventory || ids.size() > 800
                || ids.stream().anyMatch(v -> !(v instanceof String s) || s.isBlank() || s.length() > 4096)
                || !inventory && args.containsKey("relation") && (!"calls".equals(args.get("relation")) || ids.size() != 1)) {
            return REFUSED;
        }
        try {
            return envelope(facade.incomingEvidence(root, gen, ids.stream().map(String.class::cast).toList(),
                    (String) args.get("relation")));
        } catch (RuntimeException failure) {
            return REFUSED;
        }
    }

    // Preserve empty arrays, nulls and evidence positions through the compact MCP transport.
    static Map<String, Object> envelope(byte[] raw) {
        if (raw.length > 6 * 1024 * 1024 - 128) return REFUSED;
        return Map.of("payload", Base64.getEncoder().encodeToString(raw));
    }
}
