package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (SC-006) — the budget bounds SAMPLES; the summary must carry the TOTAL.
 *
 * <p><b>This test exists because the corpus run found the count missing.</b> The extractor budgeted
 * its diagnostics but never called {@code flushDiagnosticBudgets()}, so the index held at most 20
 * samples per code and NO summary — and the true total was unrecoverable. That silently defeats
 * SC-006, whose entire purpose is to publish how many templates ROADMAP #189 would recover. Killbill
 * emits 243; a reader must see 243, not "20".
 */
class JaxrsDiagnosticBudgetTest {

    @TempDir
    Path projectRoot;

    @Test
    @DisplayName("SC-006 — with more refusals than the sample limit, the SUMMARY carries the true total")
    void theSummaryCarriesTheTrueTotal() throws IOException {
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        int refusals = JaxrsDiagnostics.SAMPLE_LIMIT * 3;
        StringBuilder methods = new StringBuilder();
        for (int i = 0; i < refusals; i++) {
            // Each method's template is a constant expression — Killbill's measured shape — so each
            // one produces exactly one jaxrs.path.unresolved.
            methods.append("    @GET @Path(CONST_").append(i)
                    .append(") public String m").append(i).append("() { return null; }\n");
        }
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/R.java"), """
                package com.acme;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path("/r")
                public class R {
                %s}
                """.formatted(methods));

        ExtractionContext context = new ExtractionContext(profile(), query -> null);
        new JaxrsEndpointArtifactExtractor().extract(projectRoot, context);

        // Samples are bounded — that is the budget doing its job.
        long samples = context.diagnostics().stream()
                .filter(d -> d.code().equals(JaxrsDiagnostics.PATH_UNRESOLVED)).count();
        assertThat(samples).isLessThanOrEqualTo(JaxrsDiagnostics.SAMPLE_LIMIT);

        // ...but the TOTAL survives, which is the property SC-006 depends on.
        DiagnosticSummary summary = context.diagnosticSummaries().stream()
                .filter(s -> s.code().equals(JaxrsDiagnostics.PATH_UNRESOLVED))
                .findFirst().orElseThrow(() -> new AssertionError(
                        "no diagnostic summary for " + JaxrsDiagnostics.PATH_UNRESOLVED
                                + " — flushDiagnosticBudgets() was not called, so the true count is lost"));
        assertThat(summary.totalCount()).isEqualTo(refusals);
        assertThat(summary.sampledCount() + summary.omittedCount()).isEqualTo(refusals);
    }

    @Test
    @DisplayName("SC-006 — the total survives when BOTH artifact extractors share one context")
    void theTotalSurvivesWhenBothExtractorsShareOneContext() throws IOException {
        // Both extractors budget PATH_UNRESOLVED and both flush. If a second budgetDiagnostics call
        // on the SAME context reset that code's counter, the application pass — which normally emits
        // zero of them — would overwrite Killbill's 281 with 0, and the published SC-006 figure would
        // be a silent falsehood. The shipped manifests show one summary per code with the right
        // total, but nothing PINNED that, so this does.
        Files.createDirectories(projectRoot.resolve("src/main/java/com/acme"));
        int refusals = JaxrsDiagnostics.SAMPLE_LIMIT + 5;
        StringBuilder methods = new StringBuilder();
        for (int i = 0; i < refusals; i++) {
            methods.append("    @GET @Path(CONST_").append(i)
                    .append(") public String m").append(i).append("() { return null; }\n");
        }
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/R.java"), """
                package com.acme;
                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                @Path("/r")
                public class R {
                %s}
                """.formatted(methods));
        Files.writeString(projectRoot.resolve("src/main/java/com/acme/Api.java"), """
                package com.acme;
                import jakarta.ws.rs.ApplicationPath;
                @ApplicationPath("/api")
                public class Api {}
                """);

        ExtractionContext shared = new ExtractionContext(profile(), query -> null);
        new JaxrsEndpointArtifactExtractor().extract(projectRoot, shared);
        new JaxrsApplicationArtifactExtractor().extract(projectRoot, shared);

        List<DiagnosticSummary> summaries = shared.diagnosticSummaries().stream()
                .filter(s -> s.code().equals(JaxrsDiagnostics.PATH_UNRESOLVED)).toList();
        assertThat(summaries).isNotEmpty();
        assertThat(summaries).allSatisfy(s -> assertThat(s.totalCount()).isEqualTo(refusals));
    }

    private ProjectProfile profile() {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
    }
}
