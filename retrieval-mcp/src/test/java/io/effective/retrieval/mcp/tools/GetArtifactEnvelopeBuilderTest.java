package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.contract.RetrievalError;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.mcp.GetArtifactEnvelopes;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 129 T003/T004: full outcome-matrix test for {@link GetArtifactEnvelopes#build}.
 *
 * <p>Each test asserts EXACT values — exact error code, exact retryable boolean,
 * non-null/non-empty hint, exact generation.freshness, exact generationId, null result on error.</p>
 */
class GetArtifactEnvelopeBuilderTest {

    private static final RetrievalStatus NOT_INDEXED_STATUS =
            new RetrievalStatus(null, null, "NOT_INDEXED", List.of());

    private static final RetrievalStatus FRESH_STATUS =
            new RetrievalStatus("gen-art-1", "gen-graph-1", "FRESH", List.of());

    private static final Artifact KNOWN_ARTIFACT = new Artifact(
            "java.class:com.example.OrderService", "java.class", "orders",
            "OrderService", "com.example.OrderService", "summary", "text",
            "src/OrderService.java:L1-L5",
            Map.of(), "test-plugin", "gen-art-1",
            List.of(new Evidence("test-plugin", "src/OrderService.java", 1, 5, "class", "fixture", Confidence.EXACT)));

    // ---- (a) blank/null artifactId → request.invalid_parameter ----

    @Test
    void blankArtifactIdReturnsInvalidParameterError() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "", Optional.empty(), FRESH_STATUS, false, List.of());

        RetrievalError error = envelope.error();
        assertThat(error).isNotNull();
        assertThat(error.code()).isEqualTo("request.invalid_parameter");
        assertThat(error.retryable()).isFalse();
        assertThat(error.hint()).isNotEmpty();
        assertThat(error.message()).isNotEmpty();
        assertThat(envelope.result()).isNull();
    }

    @Test
    void nullArtifactIdReturnsInvalidParameterError() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                null, Optional.empty(), FRESH_STATUS, false, List.of());

        RetrievalError error = envelope.error();
        assertThat(error).isNotNull();
        assertThat(error.code()).isEqualTo("request.invalid_parameter");
        assertThat(error.retryable()).isFalse();
        assertThat(error.hint()).isNotEmpty();
        assertThat(envelope.result()).isNull();
    }

    @Test
    void whitespaceOnlyArtifactIdReturnsInvalidParameterError() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "   ", Optional.empty(), FRESH_STATUS, false, List.of());

        assertThat(envelope.error().code()).isEqualTo("request.invalid_parameter");
        assertThat(envelope.error().retryable()).isFalse();
        assertThat(envelope.result()).isNull();
    }

    // ---- (b) not-indexed + indexing in progress → generation.not_indexed, retryable=true ----

    @Test
    void notIndexedWithIndexingInProgressReturnsRetryableTrue() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "java.class:X", Optional.empty(), NOT_INDEXED_STATUS, true, List.of());

        RetrievalError error = envelope.error();
        assertThat(error).isNotNull();
        assertThat(error.code()).isEqualTo("generation.not_indexed");
        assertThat(error.retryable()).isTrue();
        assertThat(error.hint()).isNotEmpty();
        assertThat(error.message()).isNotEmpty();
        assertThat(envelope.result()).isNull();
    }

    @Test
    void notIndexedWithIndexingInProgressCarriesRealGenerationFreshness() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "java.class:X", Optional.empty(), NOT_INDEXED_STATUS, true, List.of());

        // REAL freshness — NOT "FAILED"
        assertThat(envelope.generation()).isNotNull();
        assertThat(envelope.generation().freshness()).isEqualTo("NOT_INDEXED");
        assertThat(envelope.generation().artifactGenerationId()).isNull();
    }

    // ---- (c) not-indexed, NOT indexing → generation.not_indexed, retryable=false ----

    @Test
    void notIndexedWithoutIndexingInProgressReturnsRetryableFalse() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "java.class:X", Optional.empty(), NOT_INDEXED_STATUS, false, List.of());

        RetrievalError error = envelope.error();
        assertThat(error).isNotNull();
        assertThat(error.code()).isEqualTo("generation.not_indexed");
        assertThat(error.retryable()).isFalse();
        assertThat(error.hint()).isNotEmpty();
        assertThat(envelope.result()).isNull();
        // REAL freshness — NOT "FAILED"
        assertThat(envelope.generation().freshness()).isEqualTo("NOT_INDEXED");
    }

    // ---- (d) generation present + artifact absent → artifact.not_found ----

    @Test
    void generationPresentButArtifactAbsentReturnsNotFoundError() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "java.class:Missing", Optional.empty(), FRESH_STATUS, false, List.of());

        RetrievalError error = envelope.error();
        assertThat(error).isNotNull();
        assertThat(error.code()).isEqualTo("artifact.not_found");
        assertThat(error.retryable()).isFalse();
        // 129 review: pin the EXACT hint so a HINTS-map key/text regression is caught.
        assertThat(error.hint()).isEqualTo("Run search_artifacts to find the correct ID, or reindex the project.");
        assertThat(error.message()).isNotEmpty();
        assertThat(envelope.result()).isNull();
    }

    @Test
    void notFoundCarriesRealGenerationFreshnessNotFailed() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "java.class:Missing", Optional.empty(), FRESH_STATUS, false, List.of());

        // Must be the REAL status freshness, NOT "FAILED"
        assertThat(envelope.generation().freshness()).isEqualTo("FRESH");
        assertThat(envelope.generation().artifactGenerationId()).isEqualTo("gen-art-1");
        assertThat(envelope.generation().graphGenerationId()).isEqualTo("gen-graph-1");
    }

    // ---- (e) artifact present → error null, result populated ----

    @Test
    void artifactPresentReturnsNullErrorAndPopulatedResult() {
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                KNOWN_ARTIFACT.id(), Optional.of(KNOWN_ARTIFACT), FRESH_STATUS, false, List.of());

        assertThat(envelope.error()).isNull();
        assertThat(envelope.result()).isEqualTo(KNOWN_ARTIFACT);
        // generation still reflects real status
        assertThat(envelope.generation().freshness()).isEqualTo("FRESH");
        assertThat(envelope.generation().artifactGenerationId()).isEqualTo("gen-art-1");
    }

    // ---- diagnostics pass-through ----

    @Test
    void diagnosticsArePassedThrough() {
        Diagnostic diag = new Diagnostic("index.indexing_in_progress", DiagnosticSeverity.INFO,
                "Indexing is running", List.of(), null, List.of(), null, "gen-diag-1", "mcp");
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "java.class:Missing", Optional.empty(), FRESH_STATUS, false, List.of(diag));

        assertThat(envelope.diagnostics()).extracting("code").containsExactly("index.indexing_in_progress");
    }

    // ---- blank-id check is FIRST (before not-indexed check) ----

    @Test
    void blankIdCheckPrecedesNotIndexedCheck() {
        // Status is NOT_INDEXED but the id is blank — blank check wins
        RetrievalEnvelope<Artifact> envelope = GetArtifactEnvelopes.build(
                "", Optional.empty(), NOT_INDEXED_STATUS, true, List.of());

        assertThat(envelope.error().code()).isEqualTo("request.invalid_parameter");
    }

    // ---- hint text is generic/project-agnostic ----

    @Test
    void hintsDoNotContainProjectSpecificText() {
        RetrievalEnvelope<Artifact> notFound = GetArtifactEnvelopes.build(
                "java.class:X", Optional.empty(), FRESH_STATUS, false, List.of());
        RetrievalEnvelope<Artifact> notIndexed = GetArtifactEnvelopes.build(
                "java.class:X", Optional.empty(), NOT_INDEXED_STATUS, false, List.of());
        RetrievalEnvelope<Artifact> invalidId = GetArtifactEnvelopes.build(
                "", Optional.empty(), FRESH_STATUS, false, List.of());

        // hints must not reference any specific project/corpus name
        for (String hint : List.of(notFound.error().hint(), notIndexed.error().hint(), invalidId.error().hint())) {
            assertThat(hint).isNotEmpty()
                    .doesNotContain("OpenMRS").doesNotContain("large enterprise corpus").doesNotContain("order");
        }
    }
}
