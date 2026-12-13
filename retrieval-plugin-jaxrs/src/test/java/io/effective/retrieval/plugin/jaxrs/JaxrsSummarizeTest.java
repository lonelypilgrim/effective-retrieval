package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — {@code summarize} is what an agent reads in a listing, so each branch matters: a
 * summary that invents a URL for an endpoint whose template was withheld would undo FR-014's whole
 * point at the one place a human actually looks.
 */
class JaxrsSummarizeTest {

    private final JaxrsRetrievalPlugin plugin = new JaxrsRetrievalPlugin();

    private static Artifact endpoint(List<String> verbs, List<String> urls) {
        return new Artifact("jaxrs.endpoint:acme.R#list()", "jaxrs.endpoint", "root", "n", "q", "s",
                "t", "src/main/java/R.java",
                Map.of("httpMethods", verbs, "urlPatterns", urls,
                        "handlerType", "acme.R", "handlerMethod", "list"),
                "jaxrs", "gen-1",
                List.of(new io.effective.retrieval.core.api.model.Evidence("jaxrs",
                        "src/main/java/R.java", 1, 2, "", "r",
                        io.effective.retrieval.core.api.model.Confidence.EXACT,
                        io.effective.retrieval.core.api.model.EvidencePrecision.EXACT_RANGE)));
    }

    @Test
    @DisplayName("a resolved endpoint summarises with its verb and template")
    void aResolvedEndpointSummarisesWithVerbAndTemplate() {
        assertThat(plugin.summarize(endpoint(List.of("GET"), List.of("/accounts/{id}"))))
                .isEqualTo("JAX-RS endpoint GET /accounts/{id} → acme.R#list");
    }

    @Test
    @DisplayName("multiple verbs and templates are joined, not truncated")
    void multipleVerbsAndTemplatesAreJoined() {
        assertThat(plugin.summarize(endpoint(List.of("GET", "POST"), List.of("/a", "/b"))))
                .isEqualTo("JAX-RS endpoint GET|POST /a,/b → acme.R#list");
    }

    @Test
    @DisplayName("FR-014 — a withheld template says so instead of inventing a URL")
    void aWithheldTemplateSaysSoInsteadOfInventingAUrl() {
        assertThat(plugin.summarize(endpoint(List.of("GET"), List.of())))
                .isEqualTo("JAX-RS endpoint GET (template unresolved) → acme.R#list");
    }

    @Test
    @DisplayName("an endpoint with no verb reads ALL, matching JAX-RS dispatch")
    void anEndpointWithNoVerbReadsAll() {
        assertThat(plugin.summarize(endpoint(List.of(), List.of("/a"))))
                .isEqualTo("JAX-RS endpoint ALL /a → acme.R#list");
    }

    @Test
    @DisplayName("a jaxrs.application summarises its prefix and declaring type")
    void aJaxrsApplicationSummarisesItsPrefixAndType() {
        assertThat(plugin.summarize(JaxrsFixtures.application("acme.Api", "/api")))
                .isEqualTo("JAX-RS application /api (acme.Api)");
    }

    @Test
    @DisplayName("a foreign artifact falls through to its own summary")
    void aForeignArtifactFallsThroughToItsOwnSummary() {
        assertThat(plugin.summarize(JaxrsFixtures.javaMethod("acme.R", "list()")))
                .isEqualTo("Java method");
    }
}
