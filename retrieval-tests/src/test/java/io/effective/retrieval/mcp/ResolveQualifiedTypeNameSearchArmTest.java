package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 514 (FR-006): 507's search name arm asks this resolver. A wrong-package FQN whose every token is
 * indexed (so 369's token grounding is silent and only the resolver can decide) is marked absent on the served
 * search page, with the resolve_symbol pointer. Before 514 the resolver answered {@code unique} with the ledger
 * class, so the arm stayed silent. The exact FQN stays unmarked.
 */
class ResolveQualifiedTypeNameSearchArmTest {

    @TempDir
    static Path projectRoot;

    private static MaddSeamTestSupport seam;

    @BeforeAll
    static void indexTheTree() throws Exception {
        write("src/main/java/com/acme/ledger/InvoiceService.java", """
                package com.acme.ledger;

                public class InvoiceService {
                }
                """);
        // Puts "billing" in the index as an identifier (369 checks identifiers, not package segments), without
        // a billing InvoiceService.
        write("src/main/java/com/acme/billing/TaxTable.java", """
                package com.acme.billing;

                public class TaxTable {
                    public String billing() {
                        return "";
                    }
                }
                """);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(new String[]{"index", projectRoot.toString(), "--format", "json"},
                new RetrievalCliFacade(service), new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(code).as(err.toString(StandardCharsets.UTF_8)).isZero();
        McpRetrievalFacade facade = new McpRetrievalFacade(service);
        seam = new MaddSeamTestSupport();
        SearchArtifactsRegistration.register(seam.gateway, new SearchArtifactsTool(facade));
        ResolveSymbolTool resolve = new ResolveSymbolTool(facade);
        seam.gateway.register(resolve.descriptor(), resolve::handle);
    }

    private static void write(String relative, String body) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body, StandardCharsets.UTF_8);
    }

    private static JsonNode search(String query) throws Exception {
        return seam.call("search_artifacts", Map.of("query", query, "maxResults", 10, "detailLevel", "standard",
                "deliveryPolicy", "direct"));
    }

    private static List<JsonNode> pointers(JsonNode page) {
        List<JsonNode> out = new ArrayList<>();
        page.path("refinementHints").forEach(h -> {
            if ("search.no_exact_match".equals(h.path("reason").asText())) {
                out.add(h);
            }
        });
        return out;
    }

    @Test
    void aWrongPackageFqnIsMarkedAbsentByTheNameArm() throws Exception {
        JsonNode page = search("com.acme.billing.InvoiceService");
        assertThat(page.has("queryGrounding")).as("369 is silent: every token is indexed; %s", page).isFalse();
        assertThat(page.path("noExactMatch").booleanValue()).as("%s", page).isTrue();
        List<JsonNode> pointers = pointers(page);
        assertThat(pointers).hasSize(1);
        assertThat(pointers.getFirst().path("suggestedPatch").path("name").asText())
                .isEqualTo("com.acme.billing.InvoiceService");
    }

    @Test
    void theExactFqnIsNotMarked() throws Exception {
        JsonNode page = search("com.acme.ledger.InvoiceService");
        assertThat(page.has("noExactMatch")).as("%s", page).isFalse();
        assertThat(pointers(page)).isEmpty();
    }
}
