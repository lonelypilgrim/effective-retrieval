package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.StructuralSearchTool;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T046, US3) — the rendering surface of {@code structural_search}: the {@code detailLevel}
 * resolution on {@link StructuralSearchTool#parse}, the per-detail-level row shape (FULL adds the
 * presentation-only {@code matchedFields}; STANDARD/SUMMARY omit it), and the per-result
 * {@code matchedAttributes} disclosure shape (key + concrete values + the MULTI any-match flag), each a
 * DISTINCT assertion over a real indexed corpus.
 */
class StructuralSearchToolRenderTest {

    @Test
    void parseResolvesDetailLevelFromTheRawInput() {
        assertThat(StructuralSearchTool.parse(Map.of("match", Map.of("kind", "java.class"))).detailLevel())
                .isEqualTo(DetailLevel.STANDARD); // default
        assertThat(StructuralSearchTool.parse(Map.of(
                "match", Map.of("kind", "java.class"), "detailLevel", "full")).detailLevel())
                .isEqualTo(DetailLevel.FULL);
        assertThat(StructuralSearchTool.parse(Map.of(
                "match", Map.of("kind", "java.class"), "detailLevel", "summary")).detailLevel())
                .isEqualTo(DetailLevel.SUMMARY);
    }

    @Test
    void fullDetailLevelAddsMatchedFieldsWhileStandardAndSummaryOmitIt(@TempDir Path root) throws IOException {
        StructuralSearchTool tool = tool(root);
        // STANDARD (default) omits matchedFields.
        Map<String, Object> standard = firstRow(tool.handle(Map.of(
                "match", Map.of("AND", List.of(Map.of("kind", "java.class"), Map.of("name", "*Service"))))));
        assertThat(standard).doesNotContainKey("matchedFields");

        // SUMMARY also omits matchedFields.
        Map<String, Object> summary = firstRow(tool.handle(Map.of(
                "match", Map.of("AND", List.of(Map.of("kind", "java.class"), Map.of("name", "*Service"))),
                "detailLevel", "summary")));
        assertThat(summary).doesNotContainKey("matchedFields");

        // FULL adds the presentation-only matched-leaf field list (== the matchedAttributes keys).
        Map<String, Object> full = firstRow(tool.handle(Map.of(
                "match", Map.of("AND", List.of(Map.of("kind", "java.class"), Map.of("name", "*Service"))),
                "detailLevel", "full")));
        assertThat(full).containsKey("matchedFields");
        assertThat(full.get("matchedFields")).isEqualTo(List.of("name"));
    }

    @Test
    void multiAttributeDiscloseAnyMatchTrueWhileSingleAttributeIsFalse(@TempDir Path root) throws IOException {
        // savePatient matches containingType (SINGLE -> anyMatch=false) AND parameterTypes (MULTI -> true).
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("AND", List.of(
                        Map.of("kind", "java.method"),
                        Map.of("containingType", "org.openmrs.api.*"),
                        Map.of("parameterTypes", "*Patient")))));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        Map<String, Object> save = data.stream()
                .filter(r -> String.valueOf(r.get("id")).contains("savePatient")).findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matched = (List<Map<String, Object>>) save.get("matchedAttributes");
        assertThat(matched).containsExactly(
                Map.of("key", "containingType",
                        "matchedValues", List.of("org.openmrs.api.PatientService"), "anyMatch", false),
                Map.of("key", "parameterTypes", "matchedValues", List.of("Patient"), "anyMatch", true));
    }

    @Test
    void singleAttributeMatchDisclosesAnyMatchFalse(@TempDir Path root) throws IOException {
        // A SINGLE attribute (name) -> the disclosed matchedAttributes entry carries anyMatch=false.
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("AND", List.of(Map.of("kind", "java.class"), Map.of("name", "*Service")))));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matched =
                (List<Map<String, Object>>) data.get(0).get("matchedAttributes");
        assertThat(matched).containsExactly(
                Map.of("key", "name", "matchedValues", List.of("PatientService"), "anyMatch", false));
    }

    // ===== helpers =====

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstRow(Map<String, Object> payload) {
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).isNotEmpty();
        return data.get(0);
    }

    private static StructuralSearchTool tool(Path root) throws IOException {
        write(root, "src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                        + "import org.openmrs.Patient;\n"
                        + "public class PatientService {\n"
                        + "    public Patient savePatient(Patient patient) { return patient; }\n"
                        + "}\n");
        write(root, "src/main/java/org/openmrs/Patient.java",
                "package org.openmrs;\npublic class Patient {}\n");
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
        return new StructuralSearchTool(new McpRetrievalFacade(service));
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
