package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Feature 180: the {@code assemble_related_context} MCP tool — ONE deterministic, LLM-free call that turns a
 * prompt + optional seed ids into a bounded, ranked, evidence-backed context packet (resources +
 * relationship paths + dedup evidence + follow-up handles). Core-tier. Shares the
 * {@code RelatedContextAssembler} service path with the CLI {@code related-context} command (constitution V).
 */
public class AssembleRelatedContextTool {

    static final int MAX_RESPONSE_SIZE = 262_144;

    // Feature 177: slim served description (the C1 sentence; MAX token-Jaccard 0.097 vs neighbors).
    // Feature 395 (ROADMAP #297): the prompt ceiling is stated on the SERVED sentence, so a caller can
    // see the limit without triggering it. One sentence, because DescriptionQualityGateTest reads an
    // interior ". " before a capital as a second one; the semicolon keeps it single.
    static final String DESCRIPTION =
            "Assemble one bounded working set for a task prompt or seed artifact, spanning related resources, "
            + "relationship paths, and ready-to-call follow-up handles; a prompt over "
            + PacketPromptBounds.CEILING + " code points is refused, never truncated.";

    static final Set<String> KNOWN_KEYS = Set.of(
            "prompt", "seedArtifactIds", "intent", "maxArtifacts", "maxLinks", "maxEvidencePerArtifact",
            "maxResponseSize", "followUpHintLimit", "maxRelationshipPaths", "includeSourceSnippets",
            "includeRankExplanation", "detailLevel", "allowedKinds", "excludedKinds");

    private final McpRetrievalFacade facade;

    public AssembleRelatedContextTool() {
        this.facade = null;
    }

    public AssembleRelatedContextTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "assemble_related_context";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("assemble_related_context", DESCRIPTION,
                "mcp/tools/assemble_related_context.schema.json",
                "mcp/tools/assemble_related_context.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("related-context", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public Object handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("AssembleRelatedContextTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        // Feature 266 (US3): unknown-parameter rejection (additionalProperties:false, FR-005/FR-008) is now owned
        // by the CENTRAL seam in McpServerMain.callTool; the inline loop was removed to converge onto one helper.
        String prompt = string(values, "prompt");
        if (prompt == null || prompt.isBlank()) {
            return error("prompt is required (minLength 1).");
        }
        RelatedIntent intent;
        try {
            intent = RelatedIntent.parseStrict(string(values, "intent"));
        } catch (IllegalArgumentException ex) {
            return error(ex.getMessage());
        }

        RelatedContextRequest.Builder builder = RelatedContextRequest.builder(prompt)
                .seedArtifactIds(stringList(values, "seedArtifactIds"))
                .intent(intent)
                .allowedKinds(stringList(values, "allowedKinds"))
                .excludedKinds(stringList(values, "excludedKinds"));
        applyInt(values, "maxArtifacts", builder::maxArtifacts);
        applyInt(values, "maxLinks", builder::maxLinks);
        applyInt(values, "maxEvidencePerArtifact", builder::maxEvidencePerArtifact);
        applyInt(values, "maxResponseSize", builder::maxResponseSize);
        applyInt(values, "followUpHintLimit", builder::followUpHintLimit);
        applyInt(values, "maxRelationshipPaths", builder::maxRelationshipPaths);
        applyBool(values, "includeSourceSnippets", builder::includeSourceSnippets);
        applyBool(values, "includeRankExplanation", builder::includeRankExplanation);
        String detailLevel = string(values, "detailLevel");
        if (detailLevel != null && !detailLevel.isBlank()) {
            builder.detailLevel(detailLevel);
        }

        RelatedContextResponse response = facade.assembleRelatedContext(builder.build());
        return response;
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", "invalid_parameters");
        payload.put("message", message);
        payload.put("tool", "assemble_related_context");
        return payload;
    }

    private static String string(Map<String, Object> values, String key) {
        Object v = values.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static List<String> stringList(Map<String, Object> values, String key) {
        Object v = values.get(key);
        if (!(v instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            if (o != null) {
                out.add(String.valueOf(o));
            }
        }
        return out;
    }

    private static void applyInt(Map<String, Object> values, String key, java.util.function.IntConsumer sink) {
        Object v = values.get(key);
        if (v instanceof Number n) {
            sink.accept(n.intValue());
        } else if (v != null) {
            try {
                sink.accept(Integer.parseInt(String.valueOf(v).trim()));
            } catch (NumberFormatException ignored) {
                // out-of-shape numeric → leave the default (the request record clamps).
            }
        }
    }

    private static void applyBool(Map<String, Object> values, String key,
                                  java.util.function.Consumer<Boolean> sink) {
        Object v = values.get(key);
        if (v instanceof Boolean b) {
            sink.accept(b);
        } else if (v != null) {
            sink.accept(Boolean.parseBoolean(String.valueOf(v).trim()));
        }
    }
}
