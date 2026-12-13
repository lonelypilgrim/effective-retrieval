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
 * Feature 350 (T040a, FR-011, FR-011a) — the mint-time cases the LINK extractor structurally cannot
 * cover, because it never sees an application artifact that was not minted.
 */
class JaxrsApplicationArtifactExtractorTest {

    private final JaxrsApplicationArtifactExtractor extractor = new JaxrsApplicationArtifactExtractor();
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    private List<Artifact> mint(String source) {
        return extractor.extractUnit(StaticJavaParser.parse(source), "src/main/java/Api.java",
                "gen-1", diagnostics);
    }

    @Test
    @DisplayName("FR-011 — a literal @ApplicationPath mints exactly one artifact with the exact prefix")
    void aLiteralApplicationPathMintsExactlyOneArtifact() {
        List<Artifact> applications = mint("""
                package acme.rest;
                @ApplicationPath("/api") class Api {}
                """);

        assertThat(applications).hasSize(1);
        Artifact application = applications.getFirst();
        assertThat(application.id()).isEqualTo("jaxrs.application:acme.rest.Api");
        assertThat(application.kind()).isEqualTo("jaxrs.application");
        assertThat(application.fields().get("applicationPath")).isEqualTo("/api");
        assertThat(application.fields().get("applicationType")).isEqualTo("acme.rest.Api");
        assertThat(application.fields().get("applicationPackage")).isEqualTo("acme.rest");
        assertThat(application.evidence().getFirst().confidence()).isEqualTo(Confidence.EXACT);
        assertThat(application.evidence().getFirst().lineStart()).isEqualTo(2);
    }

    @Test
    @DisplayName("FR-011a — a NON-derivable @ApplicationPath mints ZERO artifacts and diagnoses")
    void aNonDerivableApplicationPathMintsZeroArtifacts() {
        List<Artifact> applications = mint("""
                package acme.rest;
                @ApplicationPath(Constants.BASE) class Api {}
                """);

        // The refusal lives on the ARTIFACT extractor, not the link extractor, because the linker
        // never sees an application that was not minted — if this class assumed the linker emitted
        // the diagnostic, it would be silently dropped and the gap would be invisible.
        assertThat(applications).isEmpty();
        assertThat(diagnostics).singleElement()
                .satisfies(d -> {
                    assertThat(d.code()).isEqualTo(JaxrsDiagnostics.PATH_UNRESOLVED);
                    assertThat(d.details()).containsEntry("expression", "Constants.BASE");
                    assertThat(d.details()).containsEntry("applicationType", "acme.rest.Api");
                });
    }

    @Test
    @DisplayName("a prefix without a leading slash gains one")
    void aPrefixWithoutALeadingSlashGainsOne() {
        assertThat(mint("package acme; @ApplicationPath(\"api\") class Api {}")
                .getFirst().fields().get("applicationPath")).isEqualTo("/api");
    }

    @Test
    @DisplayName("a unit with no @ApplicationPath mints nothing and diagnoses nothing")
    void aUnitWithNoApplicationPathMintsNothing() {
        assertThat(mint("package acme; class Plain {}")).isEmpty();
        // Absence is the normal state — Killbill and Syncope declare ZERO between them — so it must
        // not produce a diagnostic per file.
        assertThat(diagnostics).isEmpty();
    }
}
