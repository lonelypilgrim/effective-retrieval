package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.StructuralSearchTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T043, US3, RC-003, SC-005) — the {@code structural_search} MCP/CLI byte-parity oracle. Two
 * INDEPENDENTLY-indexed services over the same corpus (one wrapped in the MCP facade, one in the CLI
 * facade) run the SAME request and render through the SHARED {@code StructuralSearchTool.toPayload}, then
 * serialize through the SHARED {@code ResponseJson} choke point — the rendered JSON MUST be byte-identical
 * (constitution V). Markdown/plain are renderers, out of parity scope.
 */
class StructuralSearchParityTest {

    @TempDir
    Path projectRoot;

    private McpRetrievalFacade mcp;
    private RetrievalCliFacade cli;

    @BeforeEach
    void writeCorpusAndIndexBothSurfaces() throws Exception {
        write("src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                        + "import org.openmrs.Patient;\n"
                        + "public class PatientService {\n"
                        + "    public Patient savePatient(Patient patient) { return patient; }\n"
                        + "    public void deletePatient(Patient patient, String reason) {}\n"
                        + "    public int countAll() { return 0; }\n"
                        + "}\n");
        write("src/main/java/org/openmrs/Patient.java",
                "package org.openmrs;\npublic class Patient {}\n");
        // Two SEPARATE services indexed through the production factory path (the sync fixture wiring that
        // threads the structural projection + registry), each wrapped in a single-service facade.
        RetrievalService mcpService = StructuralSearchFixture.indexAndServe(projectRoot);
        RetrievalService cliService = StructuralSearchFixture.indexAndServe(projectRoot);
        mcp = new McpRetrievalFacade(mcpService);
        cli = new RetrievalCliFacade(cliService);
    }

    private static StructuralSearchRequest crossKindRequest() {
        return new StructuralSearchRequest(new Or(List.of(
                new And(List.of(new Leaf("kind", "java.class"), new Leaf("name", "*Service"))),
                new And(List.of(new Leaf("kind", "java.method"),
                        new Leaf("containingType", "org.openmrs.api.*"),
                        new Leaf("parameterTypes", "*Patient"))))));
    }

    @Test
    void mcpAndCliRenderByteIdenticalJsonForTheSameRequest() {
        StructuralSearchRequest request = crossKindRequest();
        StructuralSearchOutcome mcpOutcome = mcp.structuralSearch(request);
        StructuralSearchOutcome cliOutcome = cli.structuralSearch(request);

        String mcpJson = ResponseJson.toJson(StructuralSearchTool.toPayload(mcpOutcome, DetailLevel.STANDARD));
        String cliJson = ResponseJson.toJson(StructuralSearchTool.toPayload(cliOutcome, DetailLevel.STANDARD));

        assertThat(cliJson).isEqualTo(mcpJson);
        // Load-bearing: parity is over a NON-trivial populated payload (3 cross-kind rows), not an empty one.
        assertThat(mcpJson).contains("java.class:org.openmrs.api.PatientService")
                .contains("java.method:org.openmrs.api.PatientService#savePatient(Patient)")
                .contains("\"data\":");
        // FR-024 contract pinned IN the parity oracle (diff-gate hardening): the per-result
        // matchedAttributes disclosure (key + matched values + MULTI any-match) is present at the
        // DEFAULT STANDARD detail level — not a FULL-only alias — so dropping it would FAIL parity here,
        // not silently false-green.
        assertThat(mcpJson)
                .contains("\"matchedAttributes\":")
                .contains("\"key\":\"parameterTypes\"")
                .contains("\"matchedValues\":[\"Patient\"]")
                .contains("\"anyMatch\":true")
                .contains("\"key\":\"name\"");
    }

    @Test
    void parityHoldsAtFullDetailLevelToo() {
        StructuralSearchRequest request = crossKindRequest();
        String mcpJson = ResponseJson.toJson(
                StructuralSearchTool.toPayload(mcp.structuralSearch(request), DetailLevel.FULL));
        String cliJson = ResponseJson.toJson(
                StructuralSearchTool.toPayload(cli.structuralSearch(request), DetailLevel.FULL));
        assertThat(cliJson).isEqualTo(mcpJson);
        // FULL exposes matchedFields; SUMMARY/STANDARD omit it — prove FULL differs from STANDARD.
        String standard = ResponseJson.toJson(
                StructuralSearchTool.toPayload(mcp.structuralSearch(request), DetailLevel.STANDARD));
        assertThat(mcpJson).contains("matchedFields");
        assertThat(standard).doesNotContain("matchedFields");
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
