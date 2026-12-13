package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.contract.RetrievalError;
import io.effective.retrieval.core.api.contract.TruncationInfo;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GetArtifactRendererTest {

    @Test
    void markdownRendersArtifactCardWithFreshnessAndEvidenceCount() {
        Evidence ev = new Evidence("test", "src/Order.java", 1, 5, "Order", "fixture", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:com.example.Order", "java.class", "orders",
                "Order", "com.example.Order", "summary text", "Order class",
                "src/Order.java:L1-L5", Map.of(), "test", "g1", List.of(ev));
        RetrievalEnvelope<Artifact> envelope = new RetrievalEnvelope<>(
                new GenerationInfo("g1", "graph-1", "CURRENT", "ph", "psh"), List.of(),
                false, TruncationInfo.none(), artifact, null);

        String md = new GetArtifactRenderer(ResponseFormat.MARKDOWN).render(envelope);

        assertThat(md).contains("# get_artifact — freshness=CURRENT");
        assertThat(md).contains("## java.class:com.example.Order");
        assertThat(md).contains("- kind: java.class");
        assertThat(md).contains("- module: orders");
        assertThat(md).contains("- name: Order");
        assertThat(md).contains("- source: src/Order.java:L1-L5");
        assertThat(md).contains("- evidence: 1 entry/ies");
    }

    @Test
    void plainRendersNotFoundBannerWhenResultIsNull() {
        RetrievalEnvelope<Artifact> envelope = new RetrievalEnvelope<>(
                new GenerationInfo("g1", "graph-1", "STALE", "ph", "psh"), List.of(),
                false, TruncationInfo.none(), null, null);

        String plain = new GetArtifactRenderer(ResponseFormat.PLAIN).render(envelope);

        assertThat(plain).contains("[NONE] Artifact not found");
        assertThat(plain).doesNotContain("🔴");
    }

    @Test
    void diagnosticsSectionAppearsWhenEnvelopeCarriesDiagnostics() {
        Diagnostic diag = new Diagnostic("search.malformed_settings", DiagnosticSeverity.WARN,
                "bad settings", List.of(), "retrieval-profile.yml", List.of(), "fix it",
                "g1", "search", Map.of());
        RetrievalEnvelope<Artifact> envelope = new RetrievalEnvelope<>(
                new GenerationInfo("g1", "graph-1", "CURRENT", "ph", "psh"), List.of(diag),
                false, TruncationInfo.none(), null, null);

        String md = new GetArtifactRenderer(ResponseFormat.MARKDOWN).render(envelope);

        assertThat(md).contains("## Diagnostics");
        assertThat(md).contains("search.malformed_settings: bad settings");
    }

    @Test
    void notFoundBannerIncludesHintWhenErrorIsPopulated() {
        // Feature 129 (T010): when the error envelope carries a hint, the renderer appends it.
        RetrievalError error = new RetrievalError("artifact.not_found", "No artifact",
                "Run search_artifacts to find the correct ID, or reindex the project.", false, Map.of());
        RetrievalEnvelope<Artifact> envelope = new RetrievalEnvelope<>(
                new GenerationInfo("g1", "graph-1", "FRESH", "ph", "psh"), List.of(),
                false, TruncationInfo.none(), null, error);

        String plain = new GetArtifactRenderer(ResponseFormat.PLAIN).render(envelope);
        String md = new GetArtifactRenderer(ResponseFormat.MARKDOWN).render(envelope);

        assertThat(plain).contains("[NONE] Artifact not found.");
        assertThat(plain).contains("Run search_artifacts to find the correct ID");
        assertThat(md).contains("Artifact not found.");
        assertThat(md).contains("Run search_artifacts to find the correct ID");
    }

    @Test
    void notFoundBannerShowsOnlyBannerWhenNoError() {
        // When error is null (legacy), only the banner shows (no hint appended).
        RetrievalEnvelope<Artifact> envelope = new RetrievalEnvelope<>(
                new GenerationInfo("g1", "graph-1", "STALE", "ph", "psh"), List.of(),
                false, TruncationInfo.none(), null, null);

        String plain = new GetArtifactRenderer(ResponseFormat.PLAIN).render(envelope);

        assertThat(plain).contains("[NONE] Artifact not found.");
        assertThat(plain).doesNotContain("Run search_artifacts");
    }

    @Test
    void truncatedEnvelopeAppendsFollowUpHint() {
        Evidence ev = new Evidence("test", "src/X.java", 1, 1, "X", "fixture", Confidence.EXACT);
        Artifact artifact = new Artifact("java.class:X", "java.class", "ops", "X", "X", "summary", "X",
                "src/X.java:L1", Map.of(), "test", "g1", List.of(ev));
        RetrievalEnvelope<Artifact> envelope = new RetrievalEnvelope<>(
                new GenerationInfo("g1", "graph-1", "CURRENT", "ph", "psh"), List.of(),
                true, new TruncationInfo(3, "MAX_RESULTS_EXCEEDED"), artifact, null);

        String md = new GetArtifactRenderer(ResponseFormat.MARKDOWN).render(envelope);
        String plain = new GetArtifactRenderer(ResponseFormat.PLAIN).render(envelope);

        assertThat(md).contains("💡 Next: Response truncated");
        assertThat(plain).contains("Next: Response truncated").doesNotContain("💡");
    }
}
