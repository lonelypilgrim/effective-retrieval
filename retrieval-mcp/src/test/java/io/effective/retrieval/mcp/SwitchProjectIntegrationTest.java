package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Feature 107 US3 (T017): {@code switch_project} binds the active project to a named on-disk root and serves
 * reads/status from it; a failed switch preserves the prior binding with a coded {@code index.switch_failed};
 * a re-switch to the active root is idempotent.
 */
class SwitchProjectIntegrationTest {
    @TempDir
    Path projectA;
    @TempDir
    Path projectB;

    /** SC-004: switch(B) then switch(A) flips the active project and the data/generation served. */
    @Test
    void switchBetweenTwoProjectsBindsAndServesEach() throws Exception {
        String genA = indexToDisk(projectA, "AlphaService");
        String genB = indexToDisk(projectB, "BetaService");
        assertThat(genA).isNotEqualTo(genB);
        McpRetrievalFacade facade = freshFacade();

        RetrievalStatus switchedToB = facade.switchProject(projectB);
        assertThat(switchedToB.freshness()).isEqualTo("FRESH");
        assertThat(switchedToB.artifactGenerationId()).isEqualTo(genB);
        assertThat(searchGeneration(facade, "BetaService")).isEqualTo(genB);
        assertThat(facade.indexStatus().artifactGenerationId()).isEqualTo(genB);

        RetrievalStatus switchedToA = facade.switchProject(projectA);
        assertThat(switchedToA.artifactGenerationId()).isEqualTo(genA);
        AgentNavigationResponse<RankedResult> aSearch =
                facade.searchArtifactsForAgent("AlphaService", null, null, controls());
        assertThat(aSearch.generationId()).isEqualTo(genA);
        assertThat(aSearch.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:module-a.AlphaService");
        assertThat(facade.indexStatus().artifactGenerationId()).isEqualTo(genA);
    }

    /** SC-005 / FR-010: a switch to a non-indexed root preserves the prior binding + index.switch_failed. */
    @Test
    void switchToNonIndexedRootPreservesPriorBindingWithSwitchFailedDiagnostic() throws Exception {
        String genA = indexToDisk(projectA, "AlphaService");
        Path empty = Files.createTempDirectory("empty-not-indexed");
        McpRetrievalFacade facade = freshFacade();
        facade.switchProject(projectA);

        RetrievalStatus failed = facade.switchProject(empty);

        assertThat(failed.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(failed.state()).isEqualTo("NOT_INDEXED");
        assertThat(failed.validationSummary()).isNull();
        assertThat(failed.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(IndexDiagnosticCodes.SWITCH_FAILED);
        assertThat(failed.diagnostics().getFirst().message())
                .contains(empty.toAbsolutePath().normalize().toString());
        // Prior binding to A is intact: reads + status still serve A.
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectA.toAbsolutePath().normalize());
        assertThat(facade.indexStatus().artifactGenerationId()).isEqualTo(genA);
        assertThat(searchGeneration(facade, "AlphaService")).isEqualTo(genA);
    }

    @Test
    void switchToNonIndexedRootNeverThrows() throws Exception {
        Path empty = Files.createTempDirectory("empty-no-throw");
        McpRetrievalFacade facade = freshFacade();

        assertThatCode(() -> facade.switchProject(empty)).doesNotThrowAnyException();
        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    /** US3 idempotent re-switch to the already-active root returns the current status. */
    @Test
    void reSwitchToActiveRootIsIdempotentAndReturnsCurrentStatus() throws Exception {
        String genA = indexToDisk(projectA, "AlphaService");
        McpRetrievalFacade facade = freshFacade();
        facade.switchProject(projectA);

        RetrievalStatus again = facade.switchProject(projectA);

        assertThat(again.freshness()).isEqualTo("FRESH");
        assertThat(again.artifactGenerationId()).isEqualTo(genA);
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectA.toAbsolutePath().normalize());
    }

    @Test
    void relativeProjectRootIsNormalizedBeforeBinding() throws Exception {
        String genA = indexToDisk(projectA, "AlphaService");
        McpRetrievalFacade facade = freshFacade();

        // A non-normalized path (…/. ) must resolve to the same absolute-normalized root.
        RetrievalStatus status = facade.switchProject(projectA.resolve("."));

        assertThat(status.artifactGenerationId()).isEqualTo(genA);
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectA.toAbsolutePath().normalize());
    }

    // ---- helpers ----

    private McpRetrievalFacade freshFacade() {
        return McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
    }

    private String searchGeneration(McpRetrievalFacade facade, String query) {
        return facade.searchArtifactsForAgent(query, null, null, controls()).generationId();
    }

    private String indexToDisk(Path root, String className) throws Exception {
        Path file = root.resolve("module-a/src/main/java/" + className + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class " + className + " {}");
        RetrievalService cli = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(root.toAbsolutePath().normalize());
        return cli.indexProject(root.toAbsolutePath().normalize()).artifactGenerationId();
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 32768, 8, 8, 50, true, Set.of(), Set.of());
    }

    /** Emits one java.class artifact per source file (so each project has a distinct searchable class). */
    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("switch-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                List<Artifact> artifacts = new java.util.ArrayList<>();
                try (var stream = Files.walk(root)) {
                    stream.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                        String name = p.getFileName().toString().replace(".java", "");
                        artifacts.add(new Artifact("java.class:module-a." + name, "java.class", "module-a",
                                name, "module-a." + name, name, name,
                                "module-a/src/main/java/" + name + ".java:L1-L1", Map.of(), "switch-fixture",
                                "fixture-generation", List.of(new Evidence("switch-fixture",
                                "module-a/src/main/java/" + name + ".java", 1, 1, "class " + name,
                                "fixture", Confidence.EXACT))));
                    });
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
                return artifacts;
            });
        }
    }
}
