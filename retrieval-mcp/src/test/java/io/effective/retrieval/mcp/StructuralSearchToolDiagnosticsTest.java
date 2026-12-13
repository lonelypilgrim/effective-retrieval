package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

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
 * Feature 272 (T046, US3, SC-007) — every validator diagnostic + the advisory + the honest-zero/empty
 * paths surfaced THROUGH the {@code structural_search} tool's rendered envelope (each a DISTINCT
 * assertion). Validation rejections ride {@code response.diagnostics()} (NOT the self-reject envelope,
 * which is reserved for unknown top-level keys / unparseable bodies); the advisory
 * {@code leading_wildcard_scan} fires on a SUCCESSFUL execution without changing the match set.
 */
class StructuralSearchToolDiagnosticsTest {

    @Test
    void contradictoryKindIsSurfacedThroughTheEnvelope(@TempDir Path root) throws IOException {
        List<String> diagnostics = diagnostics(tool(root).handle(Map.of(
                "match", Map.of("AND", List.of(
                        Map.of("kind", "java.method"), Map.of("kind", "java.class"))))));
        assertThat(diagnostics).contains("structural_search.contradictory_kind");
    }

    @Test
    void globOnExactAttributeIsSurfacedThroughTheEnvelope(@TempDir Path root) throws IOException {
        // visibility is an EXACT-style attribute -> a metacharacter value is rejected.
        List<String> diagnostics = diagnostics(tool(root).handle(Map.of(
                "match", Map.of("AND", List.of(
                        Map.of("kind", "java.method"), Map.of("visibility", "pub*"))))));
        assertThat(diagnostics).contains("structural_search.glob_on_exact_attribute");
    }

    @Test
    void predicateTooLargeIsSurfacedThroughTheEnvelope(@TempDir Path root) throws IOException {
        // A node count above 64 -> predicate_too_large. Build a flat AND of 70 kind leaves.
        List<Map<String, Object>> clauses = new java.util.ArrayList<>();
        for (int i = 0; i < 70; i++) {
            clauses.add(Map.of("name", "x" + i));
        }
        List<String> diagnostics = diagnostics(tool(root).handle(Map.of("match", Map.of("AND", clauses))));
        assertThat(diagnostics).contains("structural_search.predicate_too_large");
    }

    @Test
    void unboundedPredicateIsSurfacedThroughTheEnvelope(@TempDir Path root) throws IOException {
        // An OR-branch with neither a kind leaf nor a literal-bearing leaf (a bare wildcard).
        List<String> diagnostics = diagnostics(tool(root).handle(Map.of(
                "match", Map.of("OR", List.of(Map.of("name", "*"))))));
        assertThat(diagnostics).contains("structural_search.unbounded_predicate");
    }

    @Test
    void malformedPredicateEmptyAndIsSurfacedThroughTheEnvelope(@TempDir Path root) throws IOException {
        // An empty AND clause list is a well-typed-but-malformed predicate (validated, not parse-rejected).
        List<String> diagnostics = diagnostics(tool(root).handle(Map.of(
                "match", Map.of("AND", List.of()))));
        assertThat(diagnostics).contains("structural_search.malformed_predicate");
    }

    @Test
    void leadingWildcardOnlyBranchEmitsTheAdvisoryWithoutChangingResults(@TempDir Path root)
            throws IOException {
        // A leading-wildcard name with no kind anchor -> the advisory fires, but the match set is unchanged
        // (PatientService matches *Service either way).
        Map<String, Object> payload = tool(root).handle(Map.of("match", Map.of("name", "*Service")));
        assertThat(diagnostics(payload)).contains("structural_search.leading_wildcard_scan");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).extracting(r -> r.get("id"))
                .contains("java.class:org.openmrs.api.PatientService");
    }

    @Test
    void wellFormedZeroMatchIsAnHonestEmptySuccessNotAReject(@TempDir Path root) throws IOException {
        // A bounded query that matches nothing -> empty data, honest pageInfo, no error, no reject diagnostic.
        Map<String, Object> payload = tool(root).handle(Map.of(
                "match", Map.of("AND", List.of(
                        Map.of("kind", "java.class"), Map.of("name", "NoSuchClassName")))));
        assertThat(payload).doesNotContainKey("error");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) payload.get("data");
        assertThat(data).isEmpty();
        @SuppressWarnings("unchecked")
        Map<String, Object> pageInfo = (Map<String, Object>) payload.get("pageInfo");
        assertThat(pageInfo.get("total")).isEqualTo(0);
        assertThat(pageInfo.get("hasMore")).isEqualTo(false);
        // No rejection diagnostic present (only the absence of matches).
        assertThat(diagnostics(payload)).doesNotContain(
                "structural_search.malformed_predicate", "structural_search.unknown_attribute");
    }

    // ===== helpers =====

    @SuppressWarnings("unchecked")
    private static List<String> diagnostics(Map<String, Object> payload) {
        Object d = payload.get("diagnostics");
        return d == null ? List.of() : (List<String>) d;
    }

    private static StructuralSearchTool tool(Path root) throws IOException {
        write(root, "src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                        + "public class PatientService {\n"
                        + "    public int countAll() { return 0; }\n"
                        + "}\n");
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
