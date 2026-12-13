package io.effective.retrieval.tests.structure;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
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
 * Feature 109 (T010/TQ-007) — MCP↔CLI parity over the EXISTING {@code describe-structure} surface
 * for the two newly-provided kinds. Both {@link RetrievalCliFacade#describeStructure} and
 * {@link McpRetrievalFacade#describeArtifactStructure} route the same {@link ArtifactStructureService}
 * (wired here from {@code ServiceLoader}, mirroring the runtime factory), so a {@code db.table} and a
 * {@code test.junit.method} yield byte-identical typed sections and the same EXACT response confidence
 * through both surfaces. No new tool/command is added.
 */
class ProvidedKindStructureMcpCliParityTest {

    @Test
    void dbTableStructureIsIdenticalThroughMcpAndCli() {
        DatabaseTableIdentity identity = DatabaseTableIdentity.qualified("app", "public", "global_property",
                "explicit");
        Map<String, Object> fields = new LinkedHashMap<>(identity.fields());
        fields.put("tableProvenance", "liquibase");
        fields.put("columnCount", 4);
        Artifact table = new Artifact(identity.id(), "db.table", "root", "global_property",
                identity.qualifiedName(), "Database table " + identity.qualifiedName(), "global_property",
                "GlobalProperty.java", Map.copyOf(fields), "liquibase", "artifacts-1",
                List.of(new Evidence("liquibase", "db/gp.xml", 2, 2, "global_property", "createTable",
                        Confidence.EXACT)));

        assertParity(table, identity.id());
    }

    @Test
    void junitMethodStructureIsIdenticalThroughMcpAndCli() {
        String methodId = "test.junit.method:org.openmrs.api.PatientServiceTest#shouldCreatePatient";
        Artifact method = new Artifact(methodId, "test.junit.method", "root", "shouldCreatePatient",
                "org.openmrs.api.PatientServiceTest#shouldCreatePatient", "JUnit test", "shouldCreatePatient",
                "src/test/java/org/openmrs/api/PatientServiceTest.java",
                Map.of("testClass", "org.openmrs.api.PatientServiceTest"), "tests-junit", "artifacts-1",
                List.of(new Evidence("tests-junit", "src/test/java/org/openmrs/api/PatientServiceTest.java",
                        42, 42, "shouldCreatePatient", "test method", Confidence.EXACT)));

        assertParity(method, methodId);
    }

    @Test
    void javaMethodStructureIsIdenticalThroughMcpAndCli() {
        // Feature 115 — the java.method own-fields packet is identical through both surfaces.
        String methodId = "java.method:com.acme.Repo#save(Entity)";
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("containingType", "com.acme.Repo");
        fields.put("visibility", "public");
        fields.put("returnType", "long");
        fields.put("modifiers", List.of("public"));
        fields.put("annotations", List.of("Transactional"));
        fields.put("throwsTypes", List.of("java.io.IOException"));
        fields.put("typeParameters", List.of(Map.of("name", "T", "bounds", List.of())));
        fields.put("parameters", List.of(Map.of("name", "entity", "type", "Entity",
                "modifiers", List.of(), "annotations", List.of(), "varargs", false)));
        Artifact method = new Artifact(methodId, "java.method", "root", "save",
                "com.acme.Repo#save(Entity)", "Java method com.acme.Repo#save(Entity)", "save",
                "src/main/java/com/acme/Repo.java", Map.copyOf(fields), "java-source", "artifacts-1",
                List.of(new Evidence("java-source", "src/main/java/com/acme/Repo.java", 12, 18, "save",
                        "decl", Confidence.EXACT)));

        RetrievalCliFacade cli = new RetrievalCliFacade(wiredService(method));
        McpRetrievalFacade mcp = new McpRetrievalFacade(wiredService(method));

        ArtifactStructure cliResult = cli.describeStructure(StructureRequest.of(methodId));
        ArtifactStructure mcpResult = mcp.describeArtifactStructure(StructureRequest.of(methodId));

        assertThat(render(mcpResult)).isEqualTo(render(cliResult));
        assertThat(cliResult.responseConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(cliResult.sections()).extracting(StructureSection::name)
                .containsExactly("declaration", "parameters", "modifiers", "annotations", "throws",
                        "typeParameters");
        assertThat(cliResult.diagnostics()).noneMatch(d -> "artifact_structure.generic_fallback".equals(d.code()));
        assertThat(mcpResult.diagnostics()).noneMatch(d -> "artifact_structure.generic_fallback".equals(d.code()));
    }

    private static void assertParity(Artifact artifact, String id) {
        RetrievalCliFacade cli = new RetrievalCliFacade(wiredService(artifact));
        McpRetrievalFacade mcp = new McpRetrievalFacade(wiredService(artifact));

        ArtifactStructure cliResult = cli.describeStructure(StructureRequest.of(id));
        ArtifactStructure mcpResult = mcp.describeArtifactStructure(StructureRequest.of(id));

        assertThat(render(mcpResult)).isEqualTo(render(cliResult));
        assertThat(cliResult.responseConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(mcpResult.responseConfidence()).isEqualTo(Confidence.EXACT);
        assertThat(cliResult.sections()).extracting(StructureSection::name).containsExactly("identity");
        // Neither surface falls back to the generic fields dump.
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
