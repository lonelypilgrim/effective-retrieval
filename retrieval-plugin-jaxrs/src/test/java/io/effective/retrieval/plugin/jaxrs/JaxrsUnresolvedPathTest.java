package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — US3: the gap is visible instead of guessed.
 *
 * <p>These are Killbill's measured shapes. 243 of its 273 template values are constant expressions,
 * so this refusal path is the majority of that corpus's behaviour, not an edge case.
 */
class JaxrsUnresolvedPathTest {

    private final JaxrsEndpointArtifactExtractor extractor = new JaxrsEndpointArtifactExtractor();
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private List<Artifact> mint(String source) {
        return extractor.extractUnit(StaticJavaParser.parse(source), "src/main/java/R.java",
                "gen-1", diagnostics);
    }

    private List<Diagnostic> unresolved() {
        return diagnostics.stream()
                .filter(d -> d.code().equals(JaxrsDiagnostics.PATH_UNRESOLVED)).toList();
    }

    @Test
    @DisplayName("US3 AS1 — a constant type-level @Path mints the endpoint with an EMPTY template")
    void aConstantTypeLevelPathMintsTheEndpointWithAnEmptyTemplate() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path(JaxrsResource.ACCOUNTS_PATH)
                class AccountResource { @GET String list() { return null; } }
                """);

        // The artifact is STILL minted: the handler fact is certain even when the template is not,
        // so withholding it entirely would turn 243 diagnosable gaps into 243 missing routes.
        assertThat(endpoints).hasSize(1);
        Artifact endpoint = endpoints.getFirst();
        assertThat(endpoint.fields().get("urlPatterns")).isEqualTo(List.of());
        assertThat(endpoint.fields().get("httpMethods")).isEqualTo(List.of("GET"));
        assertThat(endpoint.fields().get("handlerType")).isEqualTo("acme.AccountResource");
        assertThat(endpoint.fields().get("architecturalRole")).isEqualTo("role.entry");

        assertThat(unresolved()).hasSize(1);
        assertThat(unresolved().getFirst().details())
                .containsEntry("expression", "JaxrsResource.ACCOUNTS_PATH");
    }

    @Test
    @DisplayName("US3 AS2 — a concat expression publishes NO partial template such as \"/\"")
    void aConcatExpressionPublishesNoPartialTemplate() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/accounts")
                class R { @GET @Path("/" + PAGINATION) String page() { return null; } }
                """);

        assertThat(endpoints.getFirst().fields().get("urlPatterns")).isEqualTo(List.of());
        assertThat(unresolved()).hasSize(1);
        assertThat(unresolved().getFirst().details())
                .containsEntry("expression", "\"/\" + PAGINATION");
    }

    @Test
    @DisplayName("US3 AS3 — a derivable CLASS path plus a non-derivable METHOD path yields EMPTY")
    void aDerivableClassPathPlusANonDerivableMethodPathYieldsEmpty() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path("/accounts")
                class R { @GET @Path(SUFFIX) String get() { return null; } }
                """);

        // Publishing "/accounts" here would be a WRONG absolute path, not a partial one: an agent
        // would route to a real, different endpoint. classLevelPath still carries the derivable half,
        // so nothing is lost — it is simply not presented as the route.
        assertThat(endpoints.getFirst().fields().get("urlPatterns")).isEqualTo(List.of());
        assertThat(endpoints.getFirst().fields().get("classLevelPath")).isEqualTo("/accounts");
    }

    @Test
    @DisplayName("FR-014 — the withheld-template endpoint keeps EXACT confidence, not a downgrade")
    void theWithheldTemplateEndpointKeepsExactConfidence() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path(CONST)
                class R { @GET String list() { return null; } }
                """);

        // The confidence describes the HANDLER fact, which is certain; the missing template is
        // carried by the diagnostic. Downgrading here would misreport a certain fact as uncertain
        // and would make every Killbill endpoint look less trustworthy than it is.
        assertThat(endpoints.getFirst().evidence().getFirst().confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    @DisplayName("FR-014 — the summary says the template is unresolved rather than inventing a URL")
    void theSummarySaysTheTemplateIsUnresolved() {
        List<Artifact> endpoints = mint("""
                package acme;
                @Path(CONST)
                class R { @GET String list() { return null; } }
                """);

        assertThat(new JaxrsRetrievalPlugin().summarize(endpoints.getFirst()))
                .isEqualTo("JAX-RS endpoint GET (template unresolved) → acme.R#list");
    }

    @Test
    @DisplayName("a fully derivable endpoint emits NO unresolved diagnostic")
    void aFullyDerivableEndpointEmitsNoUnresolvedDiagnostic() {
        mint("""
                package acme;
                @Path("/accounts")
                class R { @GET @Path("/{id}") String get(String id) { return null; } }
                """);

        assertThat(unresolved()).isEmpty();
    }
}
