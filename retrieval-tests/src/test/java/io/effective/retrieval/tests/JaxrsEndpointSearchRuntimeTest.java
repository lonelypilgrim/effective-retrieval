package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.plugin.jaxrs.JaxrsRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 — US1 through the REGISTERED plugin over a real source tree.
 *
 * <p><b>The fixture uses plain literal templates deliberately.</b> Killbill writes 243 of its 273
 * template values as constant expressions, so a Killbill-shaped fixture would be measuring ROADMAP
 * #189 rather than this feature; SC-001 already permits Killbill to miss. Fineract (98.6% literal),
 * Syncope and NiFi (100%) are the shapes this exercises.
 */
class JaxrsEndpointSearchRuntimeTest {

    @TempDir
    Path projectRoot;

    private List<Artifact> extractThroughThePlugin() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/AccountResource.java"), """
                package com.acme;

                import jakarta.ws.rs.DELETE;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;

                @Path("/1.0/kb/accounts")
                public class AccountResource {
                    @GET
                    @Path("/{accountId}")
                    public String getAccount(String accountId) { return accountId; }

                    @DELETE
                    @Path("/{accountId}")
                    public String closeAccount(String accountId) { return accountId; }
                }
                """);
        // The lexical decoy the ROADMAP row names: it contains the word "account" and outranked the
        // real handler at ~12 on token overlap, because no route fact existed to outrank it.
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/AdminResource.java"), """
                package com.acme;

                import jakarta.ws.rs.POST;
                import jakarta.ws.rs.Path;

                @Path("/1.0/kb/admin")
                public class AdminResource {
                    @POST
                    @Path("/cache/accounts")
                    public String invalidatesCacheByAccount() { return "ok"; }
                }
                """);

        List<Artifact> artifacts = new ArrayList<>();
        JaxrsRetrievalPlugin plugin = new JaxrsRetrievalPlugin();
        for (var extractor : plugin.artifactExtractors()) {
            ExtractionContext context = new ExtractionContext(profile(), query -> null);
            artifacts.addAll(extractor.extract(projectRoot, context));
        }
        return artifacts;
    }

    private ProjectProfile profile() {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
    }

    @Test
    @DisplayName("US1 — the route template exists in the graph and names the CORRECT handler")
    void theRouteTemplateExistsAndNamesTheCorrectHandler() throws IOException {
        List<Artifact> artifacts = extractThroughThePlugin();

        // Before this feature the graph had NO route fact at all, so `/1.0/kb/accounts/{accountId}`
        // could only be answered by token overlap — which put AdminResource#invalidatesCacheByAccount
        // first. Now exactly one artifact carries that template, and it is the right one.
        List<Artifact> matching = artifacts.stream()
                .filter(a -> a.fields().get("urlPatterns") instanceof List<?> urls
                        && urls.contains("/1.0/kb/accounts/{accountId}"))
                .toList();

        assertThat(matching).hasSize(2);
        assertThat(matching).extracting(a -> a.fields().get("handlerType"))
                .containsOnly("com.acme.AccountResource");
        assertThat(matching).extracting(a -> a.fields().get("handlerMethod"))
                .containsExactlyInAnyOrder("getAccount", "closeAccount");
        assertThat(matching).extracting(a -> a.fields().get("httpMethods"))
                .containsExactlyInAnyOrder(List.of("GET"), List.of("DELETE"));
    }

    @Test
    @DisplayName("US1 — every endpoint carries role.entry, so get_architecture anchors it")
    void everyEndpointCarriesRoleEntry() throws IOException {
        List<Artifact> endpoints = extractThroughThePlugin().stream()
                .filter(a -> a.kind().equals("jaxrs.endpoint")).toList();

        assertThat(endpoints).hasSize(3);
        assertThat(endpoints).allSatisfy(endpoint ->
                assertThat(endpoint.fields().get("architecturalRole")).isEqualTo("role.entry"));
    }

    @Test
    @DisplayName("the decoy resource is indexed as its OWN route, not merged with the real one")
    void theDecoyResourceIsIndexedAsItsOwnRoute() throws IOException {
        List<Artifact> artifacts = extractThroughThePlugin();

        assertThat(artifacts).extracting(a -> a.fields().get("urlPatterns"))
                .contains(List.of("/1.0/kb/admin/cache/accounts"));
        assertThat(artifacts).extracting(Artifact::id).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("US1 — search_artifacts ranks the ROUTE above the lexical decoy that beat it before")
    void searchRanksTheRouteAboveTheLexicalDecoy() throws Exception {
        // The row's actual defect: `/1.0/kb/accounts/{accountId}` ranked
        // AdminResource#invalidatesCacheByAccount FIRST on token overlap, with the correct
        // AccountResource#getAccount at ~12. Filtering minted artifacts (as the other tests here do)
        // shows the FACT exists; only calling the ranked search shows it OUTRANKS the coincidence.
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        extractThroughThePlugin();
        RetrievalCliFacade cli =
                RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);

        var results = cli.search("/1.0/kb/accounts/{accountId}", null, null,
                RetrievalControls.defaults());

        assertThat(results).isNotEmpty();
        var first = results.getFirst();
        assertThat(first.kind()).isEqualTo("jaxrs.endpoint");
        assertThat(first.artifactId()).contains("AccountResource");
        assertThat(first.artifactId()).doesNotContain("AdminResource");
    }

    @Test
    @DisplayName("evidence points at the real file and a 1-based line inside the method")
    void evidencePointsAtTheRealFileAndLine() throws IOException {
        Artifact endpoint = extractThroughThePlugin().stream()
                .filter(a -> "getAccount".equals(a.fields().get("handlerMethod")))
                .findFirst().orElseThrow();

        var evidence = endpoint.evidence().getFirst();
        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/AccountResource.java");
        assertThat(evidence.lineStart()).isEqualTo(9);
        assertThat(evidence.producer()).isEqualTo("jaxrs");
    }
}
