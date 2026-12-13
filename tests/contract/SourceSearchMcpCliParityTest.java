package contract;

import io.effective.retrieval.cli.commands.SourceSearchCommand;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;
import io.effective.retrieval.mcp.tools.SearchSourceTool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 105 US5 (constitution V): the search_source MCP tool and the source-search CLI command return
 * consistent results for equivalent requests BECAUSE they share ONE SourceContentSearchService path. This
 * test drives both surfaces over the SAME service instance + fixture and asserts equality of hits/total/
 * returned/hasMore and of the stable empty-query error code.
 */
class SourceSearchMcpCliParityTest {
    @TempDir
    Path projectRoot;

    @Test
    void mcpToolAndCliCommandReturnEqualResultsForEquivalentRequests() throws IOException {
        write("src/main/webapp/banner.css", ".a{}\n.patient-banner{}\n.b{}");
        write("src/main/java/Foo.java", "// patient-banner referenced in a comment");
        SourceContentSearchService service = new SourceContentSearchService();

        // Equivalent request through the shared service (the CLI path) ...
        SourceSearchRequest request = new SourceSearchRequest("patient-banner");
        SourceSearchResult cliResult = service.search(projectRoot, request);
        // ... and the MCP tool path (same service instance).
        Map<String, Object> mcpPayload = new SearchSourceTool(service).handle(Map.of(
                "query", "patient-banner", "projectRoot", projectRoot.toString()));

        assertThat(mcpPayload.get("total")).isEqualTo(cliResult.total());
        assertThat(mcpPayload.get("returned")).isEqualTo(cliResult.returned());
        assertThat(mcpPayload.get("hasMore")).isEqualTo(cliResult.hasMore());
        assertThat(mcpPayload.get("followupHandles")).isEqualTo(cliResult.followupHandles());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mcpHits = (List<Map<String, Object>>) mcpPayload.get("hits");
        assertThat(mcpHits).hasSize(cliResult.hits().size());
        for (int i = 0; i < mcpHits.size(); i++) {
            assertThat(mcpHits.get(i).get("path")).isEqualTo(cliResult.hits().get(i).path());
            assertThat(mcpHits.get(i).get("line")).isEqualTo(cliResult.hits().get(i).line());
            assertThat(mcpHits.get(i).get("column")).isEqualTo(cliResult.hits().get(i).column());
        }
        // The CLI render uses the same result the MCP payload was built from (one path).
        String rendered = new SourceSearchCommand(request).render(cliResult);
        assertThat(rendered).contains(cliResult.hits().get(0).handle());
    }

    /**
     * Feature 397 contract C15 (SC-005, FR-008) — the front-door hint reaches BOTH surfaces from the
     * one shared service, with the same code, the same message and the same recommended action.
     * A hint that reached only one of them would be a routing doctrine stated on one surface and not
     * the other, which is the defect feature 372 had just finished removing from the catalog.
     */
    @Test
    void theQueryShapeHintIsIdenticalAcrossBothSurfaces() throws IOException {
        write("src/main/java/PatientService.java", "class PatientService {}");
        SourceContentSearchService service = new SourceContentSearchService();

        SourceSearchResult cliResult =
                service.search(projectRoot, new SourceSearchRequest("PatientService"));
        Map<String, Object> mcpPayload = new SearchSourceTool(service).handle(Map.of(
                "query", "PatientService", "projectRoot", projectRoot.toString()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mcpDiagnostics =
                (List<Map<String, Object>>) mcpPayload.get("diagnostics");
        assertThat(mcpDiagnostics).hasSize(1);
        assertThat(cliResult.diagnostics()).hasSize(1);

        Map<String, Object> served = mcpDiagnostics.get(0);
        var cli = cliResult.diagnostics().get(0);
        assertThat(served.get("code")).isEqualTo("source.identifier_shaped_query").isEqualTo(cli.code());
        assertThat(served.get("severity")).isEqualTo("INFO").isEqualTo(cli.severity().name());
        assertThat(served.get("message")).isEqualTo(cli.message());
        assertThat(served.get("recommendedAction")).isEqualTo(cli.recommendedAction());
        assertThat(served.get("producer")).isEqualTo(cli.producer());

        // The human rendering carries both halves too (FR-013): code + message, then the action.
        String rendered = new SourceSearchCommand(new SourceSearchRequest("PatientService"))
                .render(cliResult);
        assertThat(rendered).contains("[INFO] source.identifier_shaped_query: " + cli.message());
        assertThat(rendered).contains("      -> " + cli.recommendedAction());
    }

    @Test
    void emptyQueryYieldsTheSameStableErrorCodeAcrossBothSurfaces() throws IOException {
        write("src/a.txt", "anything");
        SourceContentSearchService service = new SourceContentSearchService();

        SourceSearchResult cliResult = service.search(projectRoot, new SourceSearchRequest("  "));
        Map<String, Object> mcpPayload = new SearchSourceTool(service).handle(Map.of(
                "query", "  ", "projectRoot", projectRoot.toString()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mcpDiagnostics = (List<Map<String, Object>>) mcpPayload.get("diagnostics");
        assertThat(cliResult.diagnostics().get(0).code()).isEqualTo("source.empty_query");
        assertThat(mcpDiagnostics.get(0).get("code")).isEqualTo("source.empty_query");
        assertThat(mcpDiagnostics.get(0).get("producer")).isEqualTo(cliResult.diagnostics().get(0).producer());
    }

    @Test
    void narrowingAndBoundsAreEqualAcrossBothSurfaces() throws IOException {
        write("src/keep/A.css", "needle aa");
        write("src/keep/B.java", "needle bb");
        write("other/C.css", "needle cc");
        SourceContentSearchService service = new SourceContentSearchService();

        SourceSearchRequest request = new SourceSearchRequest(
                "needle", 50, 65536, 2, 200, "src/", null, "css");
        SourceSearchResult cliResult = service.search(projectRoot, request);
        Map<String, Object> mcpPayload = new SearchSourceTool(service).handle(Map.of(
                "query", "needle", "projectRoot", projectRoot.toString(),
                "pathPrefix", "src/", "extension", "css"));

        assertThat(cliResult.hits()).extracting(h -> h.path()).containsExactly("src/keep/A.css");
        assertThat(mcpPayload.get("total")).isEqualTo(cliResult.total());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mcpHits = (List<Map<String, Object>>) mcpPayload.get("hits");
        assertThat(mcpHits).extracting(h -> h.get("path")).containsExactly("src/keep/A.css");
    }

    @Test
    void noMatchYieldsAnEqualEmptyResultAcrossBothSurfaces() throws IOException {
        write("src/a.txt", "nothing here");
        SourceContentSearchService service = new SourceContentSearchService();

        SourceSearchResult cliResult = service.search(projectRoot, new SourceSearchRequest("absent"));
        Map<String, Object> mcpPayload = new SearchSourceTool(service).handle(Map.of(
                "query", "absent", "projectRoot", projectRoot.toString()));

        assertThat(cliResult.total()).isZero();
        assertThat(cliResult.hits()).isEmpty();
        assertThat(mcpPayload.get("total")).isEqualTo(0);
        assertThat(mcpPayload.get("hasMore")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> mcpHits = (List<Map<String, Object>>) mcpPayload.get("hits");
        assertThat(mcpHits).isEmpty();
    }

    private void write(String relativePath, String content) throws IOException {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
