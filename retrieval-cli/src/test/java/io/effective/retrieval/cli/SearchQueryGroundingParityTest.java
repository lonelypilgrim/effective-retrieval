package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.SearchCommand;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 369 (T036, branch D1) — MCP / CLI parity for {@code queryGrounding}, asserted BY TEST
 * rather than by prose (Principle V, FR-023).
 *
 * <p>Both surfaces read the SAME {@link AgentNavigationResponse}: the CLI reaches it through
 * {@code RetrievalCliFacade.searchForAgent → RetrievalService.searchArtifactsForAgent}, which is the
 * same call {@code SearchArtifactsTool} makes. The value is therefore computed once, on the shared
 * read-model path, and neither surface may derive its own — which is exactly the failure mode
 * {@code tokenizationMode} was given the same treatment for.
 *
 * <p>Both directions are asserted: present on a fire, and <strong>absent on a non-fire on BOTH
 * surfaces</strong>. A parity test that only ever compares two absences is satisfied by two surfaces
 * that both do nothing.
 */
class SearchQueryGroundingParityTest {

    private static final String GENERATION = "generation-369-parity";

    @TempDir
    Path projectRoot;

    private RetrievalService service() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifact("java.class:com.example.FooService", "FooService",
                "com.example.FooService", "foo service orders")), GENERATION);
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
    }

    private static Artifact artifact(String id, String name, String qualifiedName, String text) {
        return new Artifact(id, "java.class", "api", name, qualifiedName, "summary", text,
                "src/" + name + ".java", Map.of(), "java-source", GENERATION,
                List.of(new Evidence("java-source", "src/" + name + ".java", 1, 2, "",
                        "fixture", Confidence.EXACT)));
    }

    private AgentNavigationResponse<RankedResult> respond(RetrievalService service, String query) {
        SearchCommand command = new SearchCommand(query, null, null, 0.0, 10, 65536);
        return service.searchArtifactsForAgent(query, null, null, command.toControls(DetailLevel.FULL));
    }

    @Test
    void aFIRINGResponseCarriesTheSameStatementOnBothSurfaces() {
        RetrievalService service = service();
        AgentNavigationResponse<RankedResult> response = respond(service, "PharmacyDispenseService");

        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL, false);
        assertThat(payload).as("the MCP surface emits on a fire").containsKey("queryGrounding");
        @SuppressWarnings("unchecked")
        Map<String, Object> grounding = (Map<String, Object>) payload.get("queryGrounding");
        String statement = (String) grounding.get("statement");

        String rendered = new SearchCommand("PharmacyDispenseService", null, null, 0.0, 10, 65536)
                .render(response);
        assertThat(rendered)
                .as("the CLI renders the SAME statement, read off the same response — parity is a "
                        + "property of one shared value, not of two renderers agreeing by accident")
                .contains(statement);
        assertThat(rendered).contains(GENERATION);
    }

    @Test
    void aNONFIRINGResponseIsSILENTOnBOTHSurfaces() {
        RetrievalService service = service();
        // `fooservice` resolves; `callers` does not. The predicate is EXISTENTIAL, so this is a
        // silence — and the key must be absent from the payload AND no line rendered by the CLI.
        AgentNavigationResponse<RankedResult> response = respond(service, "FooService callers");

        Map<String, Object> payload = SearchArtifactsTool.toPayload(response, DetailLevel.FULL, false);
        assertThat(payload).doesNotContainKey("queryGrounding");
        assertThat(new ArrayList<>(payload.keySet()).getLast()).isEqualTo("tokenizationMode");

        String rendered = new SearchCommand("FooService callers", null, null, 0.0, 10, 65536)
                .render(response);
        assertThat(rendered)
                .as("the CLI is silent too — a suppressed line, never a rendered null")
                .doesNotContain("Grounding:")
                .doesNotContain("null");
    }

    @Test
    void theCliNeverAssertsAnAbsenceInTheINDEXEDPROGRAM() {
        // FR-002 / 321: the rendered sentence is one-directional by construction. It says what this
        // index does not carry at a named generation; it may never say the program lacks a construct.
        RetrievalService service = service();
        String rendered = new SearchCommand("PharmacyDispenseService", null, null, 0.0, 10, 65536)
                .render(respond(service, "PharmacyDispenseService"));
        assertThat(rendered.toLowerCase(java.util.Locale.ROOT))
                .doesNotContain("does not exist in the program")
                .doesNotContain("the program contains no")
                .doesNotContain("no such class")
                .doesNotContain("the question has no answer");
    }
}
