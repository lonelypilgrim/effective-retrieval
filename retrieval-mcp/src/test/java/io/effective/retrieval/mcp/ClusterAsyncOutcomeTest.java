package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.ClusterRecoveryFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cluster.core.ClusterPersistence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClusterAsyncOutcomeTest {
    @TempDir Path root;

    @Test
    void actualForcedMcpJobSucceedsWithPersistWarningAndKeepsPriorClusterHistory() throws Exception {
        try (var fixture = new ClusterRecoveryFixture(root, true, true)) {
            String priorGeneration = fixture.generation();
            var priorState = new ClusterPersistence().loadDetailed(fixture.workspace());
            assertThat(priorState.snapshot().clusters().getFirst().memberArtifactIds())
                    .containsExactlyInAnyOrderElementsOf(FIRST_MEMBERS);
            fixture.edit(4);
            fixture.obstructCandidate();
            var before = fixture.ownedBytes();

            JsonNode accepted = fixture.startAsyncForced();
            var completed = fixture.awaitAsync();

            assertThat(completed.jobId()).isEqualTo(accepted.path("jobId").asText());
            assertThat(completed.state()).isEqualTo("SUCCEEDED");
            assertThat(completed.freshness()).isEqualTo("FRESH");
            assertThat(completed.artifactGenerationId()).isNotBlank().isNotEqualTo(priorGeneration);
            assertThat(completed.graphGenerationId()).isEqualTo(completed.artifactGenerationId());
            var manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow();
            assertThat(manifest.generationId()).isEqualTo(completed.artifactGenerationId());
            List<Diagnostic> warnings = manifest.diagnostics().stream()
                    .filter(d -> d.code().equals("clustering.persist_error")).toList();
            assertThat(warnings).hasSize(1);
            Diagnostic warning = warnings.getFirst();
            assertThat(warning.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(warning.producer()).isEqualTo("clustering");
            assertThat(warning.generationId()).isEqualTo(manifest.generationId());
            assertThat(warning.details()).containsExactlyInAnyOrderEntriesOf(Map.of("category", "io",
                    "committed", false, "intentVisible", false, "intentDurable", false));
            assertThat(completed.diagnostics().stream().filter(d -> d.code().equals("clustering.persist_error")))
                    .containsExactly(warning);
            assertThat(GenerationPublication.inspect(root).generation()).isEqualTo(manifest.generationId());
            assertThat(GenerationPublication.inspect(root).incomplete()).isFalse();

            JsonNode inspected = fixture.call("manage_project_index", Map.of("action", "inspect", "projectRoot",
                    root.toString(), "verbose", true));
            assertThat(inspected.path("state").asText()).isEqualTo("SUCCEEDED");
            assertThat(inspected.path("jobId").asText()).isEqualTo(completed.jobId());
            JsonNode servedWarning = diagnostic(inspected, "clustering.persist_error");
            assertThat(servedWarning.path("severity").asText()).isEqualTo("WARN");
            assertThat(servedWarning.path("generationId").asText()).isEqualTo(manifest.generationId());
            assertThat(servedWarning.path("message").asText()).isEqualTo(warning.message());
            assertThat(servedWarning.path("recommendedAction").asText()).isEqualTo(warning.recommendedAction());
            assertThat(servedWarning.path("producer").asText()).isEqualTo(warning.producer());
            // The status transport deliberately omits arbitrary diagnostic details; the full typed
            // warning above must survive manifest/async delivery without weakening that safety rule.
            assertThat(servedWarning.has("details")).isFalse();
            assertThat(fixture.ownedBytes()).isEqualTo(before);
            var retained = new ClusterPersistence().loadDetailed(fixture.workspace());
            assertThat(retained.snapshot()).isEqualTo(priorState.snapshot());
            assertThat(retained.lineage()).isEqualTo(priorState.lineage());
            assertThat(retained.recovered()).isFalse();
            JsonNode clusters = fixture.cluster("list", "unused");
            assertThat(clusters.path("generation").asText()).isEqualTo(priorGeneration);
            assertThat(codes(clusters)).containsExactly("retrieval.stale_generation");
            assertThat(fixture.service.loadStoredIndex(root).artifactGenerationId()).isEqualTo(manifest.generationId());
            assertThat(fixture.service.getArtifact(EXTRA)).isPresent();
        }
    }
}
