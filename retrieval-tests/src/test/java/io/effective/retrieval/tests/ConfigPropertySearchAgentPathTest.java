package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 082R US1 — config.property retrieval through the AGENT/TOOL path
 * ({@link RetrievalService#searchArtifactsForAgent}, the layer the {@code search_artifacts} MCP tool
 * uses) rather than {@code LuceneArtifactSearch.search} directly (which feature 071 already guards).
 *
 * <p><b>Reproduction outcome (T002, 2026-06-01).</b> The large enterprise corpus benchmark reported
 * {@code search_artifacts(kindFilter=config.property, query="platform.session.store.type")}
 * returning 0 results + {@code retrieval.over_constrained} for this 4-segment dotted key. This test
 * could <em>not</em> reproduce that against the current code with a real-pipeline synthetic fixture:
 * the 4-segment key resolves correctly. The benchmark symptom is therefore not a current search-path
 * defect — most plausibly a pre-feature-071 stale index at benchmark time, or a large-enterprise-specific
 * indexing/resource-root condition (the property never being indexed). See
 * {@code specs/082R-regressions-known-gaps/research.md} Decision A1-not-repro. This class is the
 * permanent regression guard locking the long-dotted-key + agent-path contract that 071 (2–3-segment,
 * direct-Lucene only) never covered, so the symptom cannot silently return.
 */
class ConfigPropertySearchAgentPathTest {

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() throws IOException {
        // 2-, 3-, and 4-segment keys; a key whose VALUE contains dots; and a Java class whose simple
        // name collides with a property segment, so kind isolation is meaningfully exercised.
        write("src/main/resources/app.properties",
                "server.port=8080\n"
                + "mail.smtp.host=localhost\n"
                + "platform.session.store.type=db\n"
                + "a.b=c.d.e\n");
        write("src/main/java/com/acme/Store.java",
                "package com.acme;\npublic class Store {\n    public void open() {}\n}\n");

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        new IndexingCoordinator(lucene, new GraphSnapshotStore(), manifestStore, plugins).index(projectRoot);
        service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), manifestStore, projectRoot);
    }

    @Test
    void fourSegmentDottedKeyResolvesThroughAgentPathWithKindFilter() {
        AgentNavigationResponse<RankedResult> response = agentSearch(
                "platform.session.store.type", "config.property");

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .as("4-segment dotted key must resolve to its typed config.property artifact")
                .contains("config.property:platform.session.store.type");
        assertThat(response.data().getFirst().artifactId())
                .as("the exact-key artifact must be the top-ranked result")
                .isEqualTo("config.property:platform.session.store.type");
        assertThat(response.diagnostics())
                .as("an existing key must not surface the over-constrained symptom diagnostic")
                .doesNotContain("retrieval.over_constrained");
    }

    @Test
    void fullDottedKeyResolvesWithoutKindFilterAlongsideOtherKinds() {
        AgentNavigationResponse<RankedResult> response = agentSearch(
                "platform.session.store.type", null);

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .as("the typed config.property is not suppressed when no kind filter is set")
                .contains("config.property:platform.session.store.type");
    }

    @Test
    void twoSegmentKeyStillResolves() {
        // Non-regression of feature-071 guarantees, now also asserted on the agent path.
        assertThat(agentSearch("server.port", "config.property").data())
                .extracting(RankedResult::artifactId).contains("config.property:server.port");
    }

    @Test
    void keyWhoseValueContainsDotsResolvesByItsKey() {
        assertThat(agentSearch("a.b", "config.property").data())
                .extracting(RankedResult::artifactId).contains("config.property:a.b");
    }

    @Test
    void absentDottedKeyReturnsEmptyWithOverConstrainedDiagnostic() {
        AgentNavigationResponse<RankedResult> response = agentSearch(
                "does.not.exist.anywhere", "config.property");

        assertThat(response.data())
                .as("a genuinely absent key returns no results")
                .isEmpty();
        assertThat(response.diagnostics())
                .as("the over-constrained diagnostic is correct for a real miss under a kind filter")
                .containsExactly("retrieval.over_constrained");
    }

    @Test
    void kindFilterIsolatesConfigPropertyFromCollidingJavaClass() {
        // "store" matches both config.property:platform.session.store.type (segment) and
        // java.class:com.acme.Store (name). kindFilter must keep only the property.
        AgentNavigationResponse<RankedResult> props = agentSearch("store", "config.property");
        assertThat(props.data()).extracting(RankedResult::artifactId)
                .contains("config.property:platform.session.store.type")
                .doesNotContain("java.class:com.acme.Store");

        AgentNavigationResponse<RankedResult> classes = agentSearch("store", "java.class");
        assertThat(classes.data()).extracting(RankedResult::artifactId)
                .contains("java.class:com.acme.Store")
                .doesNotContain("config.property:platform.session.store.type");
    }

    private AgentNavigationResponse<RankedResult> agentSearch(String query, String kindFilter) {
        return service.searchArtifactsForAgent(query, kindFilter, null, RetrievalControls.defaults());
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
