package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 196 (T012) — FR-002 trigger (c): the parked-project reload-guard seam. A service bound
 * to P1 (via {@code loadStoredIndex} — live FSDirectory + warm cached reader) is parked while P1
 * is reindexed OUT-OF-BAND by a SEPARATE coordinator/`LuceneArtifactSearch` (the CLI-process
 * equivalent); switching back via {@code loadStoredIndex(P1)} must serve P1's NEW generation on
 * the very next read — the idempotency guard must NEVER be satisfied by a STALE cached reader's
 * generation view.
 *
 * <p>Mechanism note (recorded as an implementation deviation in ANALYSIS.md): with the Q2
 * reader-free {@code currentGenerationId()} the guard's input IS disk truth, so after the
 * out-of-band reindex the guard legitimately short-circuits (disk generation == new manifest
 * generation) — and the staleness protection is the read-side commit-id revalidation, which this
 * test pins by asserting the FIRST read after switch-back serves the new generation's bytes
 * (SC-005). This also empirically asserts the plan-critique I-3 mechanism on the out-of-band
 * seam: the parked in-JVM FSDirectory observes the externally-swapped segments file because
 * {@code FSDirectory.listAll()} re-resolves the stored {@code Path} per call.
 */
class ParkedProjectReloadGuardTest {

    @TempDir
    Path projectRoot;

    @Test
    void switchBackAfterOutOfBandReindexServesTheNewGenerationOnTheVeryNextRead() throws Exception {
        writeProject();
        // Initial P1 index (generation 1, artifact OrderQueryV1) + a fresh service BOUND via
        // loadStoredIndex (live FSDirectory, the parked-project shape).
        RetrievalRuntimeFactory factoryV1 = RetrievalRuntimeFactory.withPlugins(
                List.of(new FixturePlugin("OrderQueryV1")));
        RetrievalStatus indexed = factoryV1.create(projectRoot).indexProject(projectRoot);
        RetrievalService parked = factoryV1.create(projectRoot);
        RetrievalStatus bound = parked.loadStoredIndex(projectRoot);
        assertThat(bound.freshness()).isEqualTo("FRESH");
        assertThat(bound.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        // Warm read: the cached reader now holds the generation-1 view.
        assertThat(search(parked, "OrderQueryV1")).extracting(RankedResult::artifactId)
                .containsExactly("java.class:orders.OrderQueryV1");

        // OUT-OF-BAND reindex of P1 by a SEPARATE coordinator + LuceneArtifactSearch (the CLI
        // process equivalent): new generation, OrderQueryV1 replaced by OrderQueryV2.
        RetrievalStatus reindexed = RetrievalRuntimeFactory.withPlugins(
                        List.of(new FixturePlugin("OrderQueryV2")))
                .create(projectRoot).indexProject(projectRoot);
        assertThat(reindexed.artifactGenerationId()).isNotEqualTo(indexed.artifactGenerationId());

        // Switch back: the guard compares the manifest generation against ON-DISK truth (Q2 —
        // never a stale cached view) and the next read serves P1's NEW generation.
        RetrievalStatus reloaded = parked.loadStoredIndex(projectRoot);
        assertThat(reloaded.freshness()).isEqualTo("FRESH");
        assertThat(reloaded.artifactGenerationId()).isEqualTo(reindexed.artifactGenerationId());
        assertThat(search(parked, "OrderQueryV2")).extracting(RankedResult::artifactId)
                .containsExactly("java.class:orders.OrderQueryV2");
        // SC-005: what the guard promises is that the OLD generation's artifact is GONE -- not that
        // the query returns nothing. Under the identifier-aware default `OrderQueryV1` and
        // `OrderQueryV2` share the constituents `order`/`query`, so isEmpty() was asserting the
        // analyzer rather than the reload. Absence of the old id is the invariant, under either mode.
        assertThat(search(parked, "OrderQueryV1")).extracting(RankedResult::artifactId)
                .doesNotContain("java.class:orders.OrderQueryV1");
    }

    @Test
    void plainRebindWithNoOutOfBandChangeKeepsServingIdenticalResults() throws Exception {
        writeProject();
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(
                List.of(new FixturePlugin("OrderQueryV1")));
        RetrievalStatus indexed = factory.create(projectRoot).indexProject(projectRoot);
        RetrievalService service = factory.create(projectRoot);
        service.loadStoredIndex(projectRoot);
        List<RankedResult> before = search(service, "OrderQueryV1");
        assertThat(before).isNotEmpty();

        RetrievalStatus rebound = service.loadStoredIndex(projectRoot); // idempotent rebind

        assertThat(rebound.freshness()).isEqualTo("FRESH");
        assertThat(rebound.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
        assertThat(search(service, "OrderQueryV1")).containsExactlyElementsOf(before);
    }

    private static List<RankedResult> search(RetrievalService service, String query) {
        return service.searchArtifacts(query, "java.class", "orders", RetrievalControls.defaults());
    }

    private void writeProject() throws Exception {
        write(projectRoot.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>orders</module>
                  </modules>
                </project>
                """);
        write(projectRoot.resolve("orders/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                  </modules>
                </project>
                """);
        write(projectRoot.resolve("orders/src/main/java/OrderQuery.java"), "class OrderQuery {}");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        private final String artifactName;

        FixturePlugin(String artifactName) {
            this.artifactName = artifactName;
        }

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact(
                    "java.class:orders." + artifactName, "java.class", "orders", artifactName,
                    "orders." + artifactName, artifactName, artifactName,
                    "orders/src/main/java/OrderQuery.java:L1-L1", Map.of(), "fixture",
                    "fixture-generation", List.of(new Evidence("fixture",
                    "orders/src/main/java/OrderQuery.java", 1, 1, "class OrderQuery", "fixture",
                    Confidence.EXACT)))));
        }
    }
}
