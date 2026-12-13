package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.Summary;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 — the MCP tool handler input-parsing + validation branches (FR-002/FR-005/FR-008), the
 * descriptor + slim description, and that bounded controls thread through to the request the facade sees.
 */
class AssembleRelatedContextToolTest {

    /** A facade stub that captures the request it is handed and returns an empty packet. */
    private static final class CapturingFacade extends McpRetrievalFacade {
        final AtomicReference<RelatedContextRequest> captured = new AtomicReference<>();

        CapturingFacade() {
            super(new io.effective.retrieval.core.runtime.service.RetrievalService());
        }

        @Override
        public RelatedContextResponse assembleRelatedContext(RelatedContextRequest request) {
            captured.set(request);
            return new RelatedContextResponse("p", "understand", "low", List.of(), "g", "index:g:g", "FRESH",
                    Summary.ofDeterministic("s"), List.of(), List.of(), List.of(), List.of(), List.of(),
                    null, List.of());
        }
    }

    @Test
    void descriptorIsCoreSlimAndReadOnly() {
        AssembleRelatedContextTool tool = new AssembleRelatedContextTool();
        assertThat(tool.name()).isEqualTo("assemble_related_context");
        assertThat(tool.descriptor().description()).isEqualTo(AssembleRelatedContextTool.DESCRIPTION);
        assertThat(AssembleRelatedContextTool.DESCRIPTION).contains("working").contains("related");
        // single sentence: exactly one terminal period, none interior.
        assertThat(AssembleRelatedContextTool.DESCRIPTION.chars().filter(c -> c == '.').count()).isEqualTo(1);
        assertThat(AssembleRelatedContextTool.DESCRIPTION).endsWith(".");
    }

    @Test
    void unknownKeyIsRejectedByTheCentralSeam() {
        // Feature 266 (US3): the unknown-parameter rejection moved from the tool's inline guard to the CENTRAL
        // seam in McpServerMain.callTool. The tool's own allowed-key set still pins which keys are valid; the
        // end-to-end rejection is asserted through the gateway in UnknownParameterSeamTest. Here we assert the
        // tool still declares "weirdKey" as NOT allowed (the source of the central map's key set for this tool).
        assertThat(AssembleRelatedContextTool.KNOWN_KEYS).doesNotContain("weirdKey");
        assertThat(AssembleRelatedContextTool.KNOWN_KEYS).contains("prompt", "intent");
    }

    @Test
    void missingPromptIsRejected() {
        AssembleRelatedContextTool tool = new AssembleRelatedContextTool(new CapturingFacade());
        assertThat(((Map<?, ?>) tool.handle(Map.of())).get("error")).isEqualTo("invalid_parameters");
        assertThat(((Map<?, ?>) tool.handle(Map.of("prompt", "  "))).get("error")).isEqualTo("invalid_parameters");
    }

    @Test
    void deferredIntentIsRejected() {
        AssembleRelatedContextTool tool = new AssembleRelatedContextTool(new CapturingFacade());
        Object out = tool.handle(Map.of("prompt", "x", "intent", "security"));
        assertThat(((Map<?, ?>) out).get("error")).isEqualTo("invalid_parameters");
    }

    @Test
    void llmKeyIsNotInTheAllowedSet() {
        // Feature 266 (US3): an LLM-style key (e.g. llmSummaryStyle) is NOT in the allowed set, so the central
        // seam rejects it (FR-005/FR-008 intent preserved; end-to-end rejection in UnknownParameterSeamTest).
        assertThat(AssembleRelatedContextTool.KNOWN_KEYS).doesNotContain("llmSummaryStyle");
    }

    @Test
    void boundedControlsThreadThroughToTheRequest() {
        CapturingFacade facade = new CapturingFacade();
        AssembleRelatedContextTool tool = new AssembleRelatedContextTool(facade);
        tool.handle(Map.of(
                "prompt", "understand x",
                "intent", "modify",
                "maxArtifacts", 10,
                "maxRelationshipPaths", 5,
                "maxResponseSize", 8192,
                "followUpHintLimit", 3,
                "includeSourceSnippets", true,
                "includeRankExplanation", false,
                "seedArtifactIds", List.of("a:b"),
                "excludedKinds", List.of("doc.markdown")));
        RelatedContextRequest r = facade.captured.get();
        assertThat(r.intent().wire()).isEqualTo("modify");
        assertThat(r.maxArtifacts()).isEqualTo(10);
        assertThat(r.maxRelationshipPaths()).isEqualTo(5);
        assertThat(r.maxResponseSize()).isEqualTo(8192);
        assertThat(r.followUpHintLimit()).isEqualTo(3);
        assertThat(r.includeSourceSnippets()).isTrue();
        assertThat(r.includeRankExplanation()).isFalse();
        assertThat(r.seedArtifactIds()).containsExactly("a:b");
        assertThat(r.excludedKinds()).containsExactly("doc.markdown");
    }

    @Test
    void validRequestReturnsThePacketRecord() {
        AssembleRelatedContextTool tool = new AssembleRelatedContextTool(new CapturingFacade());
        Object out = tool.handle(Map.of("prompt", "understand x"));
        assertThat(out).isInstanceOf(RelatedContextResponse.class);
    }

    // -----------------------------------------------------------------------------------------------
    // Feature 335 (T022a / RC-005 case 10) — the corrected kind-control descriptions.
    //
    // Asserted by EXACT equality, not `contains`. After 335 the shipped sentence "not new discovery" is
    // FALSE for allowedKinds in the strong sense: narrowing the search surfaces artifacts the unnarrowed
    // top-N never returned, so an artifact that previously could not appear in a packet at all can now
    // anchor one. A schema description that lies is strictly worse than one that is silent.
    // -----------------------------------------------------------------------------------------------

    @Test
    void maxLinksDocumentsTheTopLevelHopLimitAndZero() throws Exception {
        var property = kindProperty("maxLinks");

        assertThat(property.get("description")).isEqualTo(
                "Maximum emitted hops across top-level relationship paths. Zero omits paths while retaining "
                        + "related resource expansion.");
        assertThat(property).containsEntry("minimum", 0).containsEntry("maximum", 300).containsEntry("default", 60);
    }

    @Test
    void allowedKindsDescriptionStatesThatItNarrowsTheSeedSearch() throws Exception {
        java.util.Map<String, Object> property = kindProperty("allowedKinds");

        assertThat(property.get("description")).isEqualTo(
                "Artifact kinds this packet may anchor on and contain. Applied inside the seed search, so "
                + "it selects which artifacts anchor the packet, and again to expansion candidates. Because "
                + "it narrows the search itself, it CAN surface an artifact the unnarrowed search would not "
                + "have returned - it is not a pure post-filter. Discovered seeds honour it; seeds you "
                + "supply by id do not.");
        assertThat(property.get("type")).isEqualTo("array");
        assertThat(property.get("default")).isEqualTo(java.util.List.of());
    }

    @Test
    void excludedKindsDescriptionDisclosesTheSearchedWindowBound() throws Exception {
        java.util.Map<String, Object> property = kindProperty("excludedKinds");

        assertThat(property.get("description")).isEqualTo(
                "Artifact kinds this packet must not anchor on or contain. Applied AFTER the seed search "
                + "(the search has no kind-exclusion control) and to expansion candidates. Consequence: if "
                + "every row inside the searched window is an excluded kind or does not resolve to an indexed "
                + "artifact, no seed is discovered even when "
                + "an eligible artifact ranks below the window - the packet comes back honestly empty rather "
                + "than widening the search. Discovered seeds honour it; seeds you supply by id do not.");
        assertThat(property.get("type")).isEqualTo("array");
        assertThat(property.get("default")).isEqualTo(java.util.List.of());
    }

    @Test
    void theStaleNotNewDiscoveryClaimSurvivesNowhereInTheSchema() throws Exception {
        // A targeted assertion, because the realistic failure mode is one of the two fields being corrected
        // and the other keeping the copy-pasted sentence.
        assertThat(java.nio.file.Files.readString(schemaPath()))
                .as("after 335 this sentence is false for allowedKinds, so it must survive on neither field")
                .doesNotContain("not new discovery");
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, Object> kindProperty(String name) throws Exception {
        java.util.Map<String, Object> schema = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(schemaPath().toFile(), java.util.Map.class);
        java.util.Map<String, Object> input =
                (java.util.Map<String, Object>) schema.get("inputSchema");
        java.util.Map<String, Object> properties =
                (java.util.Map<String, Object>) input.get("properties");
        return (java.util.Map<String, Object>) properties.get(name);
    }

    private static java.nio.file.Path schemaPath() {
        java.nio.file.Path current = java.nio.file.Path.of("").toAbsolutePath();
        while (current != null
                && !java.nio.file.Files.exists(current.resolve("retrieval-mcp/pom.xml"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Unable to locate repo root");
        }
        return current.resolve(
                "retrieval-mcp/src/main/resources/mcp/tools/assemble_related_context.schema.json");
    }
}
