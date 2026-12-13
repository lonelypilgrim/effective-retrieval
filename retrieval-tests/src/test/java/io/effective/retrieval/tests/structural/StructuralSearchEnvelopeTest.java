package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Or;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 272 (T029c/T031/T033, US1) — honest-empty/freshness (RC-004), ordering determinism
 * including a {@code config.property} result lacking {@code qualifiedName}, and the advisory
 * {@code leading_wildcard_scan} diagnostic on a SUCCESSFUL leading-wildcard-only branch (G2/FR-025a).
 */
class StructuralSearchEnvelopeTest {

    @TempDir
    Path projectRoot;

    private RetrievalService indexed() throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/java/org/openmrs/api/PatientService.java",
                "package org.openmrs.api;\n"
                + "public class PatientService {\n"
                + "    public void save() {}\n"
                + "}\n");
        StructuralSearchFixture.write(projectRoot, "src/main/resources/app.properties",
                "hibernate.dialect=H2\n");
        return StructuralSearchFixture.indexAndServe(projectRoot);
    }

    @Test
    void wellFormedQueryMatchingNothingIsHonestEmptySuccessWithGenerationMetadata() throws IOException {
        RetrievalService service = indexed();
        AgentNavigationResponse<RankedResult> response = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "java.method"), new Leaf("name", "DoesNotExist")))));
        assertThat(response.data()).isEmpty();
        assertThat(response.truncated()).isFalse();
        // An honest empty SUCCESS carries a real generationId (not a rejection diagnostic).
        assertThat(response.generationId()).isNotBlank().isNotEqualTo("not-indexed");
        assertThat(response.diagnostics())
                .doesNotContain(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE)
                .doesNotContain("generation.not_indexed");
        assertThat(response.pageInfo().total()).isZero();
    }

    @Test
    void notIndexedGenerationReportsFreshnessOnSuccessEnvelope() {
        // No index built -> bare facade reports not-indexed honestly (no NPE, not a rejection).
        RetrievalService bare = new RetrievalService();
        AgentNavigationResponse<RankedResult> response = bare.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "java.method"), new Leaf("name", "*")))));
        assertThat(response.data()).isEmpty();
        assertThat(response.generationId()).isEqualTo("not-indexed");
        assertThat(response.diagnostics()).contains("generation.not_indexed");
    }

    @Test
    void notIndexedFreshnessAlsoRidesARejectionEnvelope() {
        RetrievalService bare = new RetrievalService();
        // A malformed predicate is rejected, AND the freshness state is still reported (RC-004).
        AgentNavigationResponse<RankedResult> response = bare.structuralSearch(new StructuralSearchRequest(
                new And(List.of())));
        assertThat(response.diagnostics())
                .contains(StructuralSearchDiagnosticCodes.MALFORMED_PREDICATE)
                .contains("generation.not_indexed");
    }

    @Test
    void orderingFallsBackToNameThenIdForConfigPropertyLackingQualifiedName() throws IOException {
        RetrievalService service = indexed();
        // config.property artifacts have a blank qualifiedName, so they order by name (== key) then id.
        StructuralSearchFixture.write(projectRoot, "src/main/resources/more.properties",
                "alpha.one=1\nbeta.two=2\n");
        // Re-index to pick up the new file deterministically.
        service.indexProjectForced(projectRoot);
        AgentNavigationResponse<RankedResult> response = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "*")))));
        List<String> ids = response.data().stream().map(RankedResult::artifactId).toList();
        assertThat(ids).containsExactly(
                "config.property:alpha.one",
                "config.property:beta.two",
                "config.property:hibernate.dialect");
        // Repeat run is byte-identical in order.
        assertThat(service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(new Leaf("kind", "config.property"), new Leaf("key", "*"))))).data().stream()
                .map(RankedResult::artifactId).toList()).isEqualTo(ids);
    }

    @Test
    void leadingWildcardOnlyBranchEmitsAdvisoryWithoutChangingResults() throws IOException {
        RetrievalService service = indexed();
        // The OR branch {name=*Service} is leading-wildcard-only and has no kind... but it must be
        // bounded for validation, so we keep a kind leaf. A leading-wildcard glob (*Service) on a
        // kind-bounded branch still triggers the advisory while returning the same result set.
        AgentNavigationResponse<RankedResult> withAdvisory = service.structuralSearch(new StructuralSearchRequest(
                new Or(List.of(new And(List.of(new Leaf("name", "*Service")))))));
        assertThat(withAdvisory.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:org.openmrs.api.PatientService");
        assertThat(withAdvisory.diagnostics()).contains(StructuralSearchDiagnosticCodes.LEADING_WILDCARD_SCAN);

        // A non-leading-wildcard equivalent (anchored literal) returns the SAME set, NO advisory.
        AgentNavigationResponse<RankedResult> anchored = service.structuralSearch(new StructuralSearchRequest(
                new Or(List.of(new And(List.of(new Leaf("name", "Patient*")))))));
        assertThat(anchored.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:org.openmrs.api.PatientService");
        assertThat(anchored.diagnostics()).doesNotContain(StructuralSearchDiagnosticCodes.LEADING_WILDCARD_SCAN);
    }
}
