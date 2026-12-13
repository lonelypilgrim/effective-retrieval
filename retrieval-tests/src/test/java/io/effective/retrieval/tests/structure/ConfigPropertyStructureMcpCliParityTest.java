package io.effective.retrieval.tests.structure;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 114 (TQ-005) — MCP↔CLI parity over the EXISTING {@code describe-structure} surface for the
 * newly-provided {@code config.property} kind, plus proof that {@code ServiceLoader} actually routes
 * the kind to {@code ConfigPropertyStructureProvider} (a wrong service-file class name would re-trigger
 * the generic fallback — caught here). No new tool/command is added.
 */
class ConfigPropertyStructureMcpCliParityTest {

    @Test
    void configPropertyStructureIsIdenticalThroughMcpAndCli() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("key", "error.title");
        fields.put("duplicateOccurrenceCount", 19);
        Artifact property = new Artifact("config.property:error.title", "config.property", "root",
                "error.title", "error.title", "Configuration property error.title", "error.title",
                "src/main/resources/messages.properties", Map.copyOf(fields), "properties", "artifacts-1",
                List.of(new Evidence("properties", "src/main/resources/messages.properties", 4, 4,
                                "error.title", "Configuration property declaration", Confidence.EXACT),
                        new Evidence("properties", "src/main/resources/messages_fr.properties", 9, 9,
                                "error.title", "Configuration property declaration", Confidence.EXACT)));

        RetrievalCliFacade cli = new RetrievalCliFacade(wiredService(property));
        McpRetrievalFacade mcp = new McpRetrievalFacade(wiredService(property));

        ArtifactStructure cliResult = cli.describeStructure(StructureRequest.of(property.id()));
        ArtifactStructure mcpResult = mcp.describeArtifactStructure(StructureRequest.of(property.id()));

        assertThat(render(mcpResult)).isEqualTo(render(cliResult));
        assertThat(cliResult.responseConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(mcpResult.responseConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(cliResult.sections()).extracting(StructureSection::name)
                .containsExactly("key", "declaringFiles");
        // ServiceLoader routed config.property to the provider — neither surface falls back.
        assertThat(cliResult.diagnostics()).noneMatch(d -> "artifact_structure.generic_fallback".equals(d.code()));
        assertThat(mcpResult.diagnostics()).noneMatch(d -> "artifact_structure.generic_fallback".equals(d.code()));
    }

    private static RetrievalService wiredService(Artifact artifact) {
        ArtifactStructureService structure =
                new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());
        RetrievalService service = new RetrievalService().withStructureService(structure);
        service.addArtifacts(List.of(artifact));
        return service;
    }

    private static String render(ArtifactStructure result) {
        StringBuilder sb = new StringBuilder();
        for (StructureSection section : result.sections()) {
            sb.append(section.name()).append('|').append(section.title()).append('\n');
            for (StructureSectionItem item : section.items()) {
                sb.append("  ").append(item.label()).append('=').append(item.value())
                        .append('#').append(item.kind()).append('@').append(item.line()).append('\n');
            }
        }
        return sb.toString();
    }
}
