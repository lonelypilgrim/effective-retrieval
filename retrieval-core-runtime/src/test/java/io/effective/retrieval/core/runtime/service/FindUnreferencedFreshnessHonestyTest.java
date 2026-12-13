package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 235 (FU-192-1, FR-001/FR-002/SC-001/SC-002) — {@code find_unreferenced} MUST report the honest
 * per-call freshness verdict ({@code status().freshness()}, recomputed from the on-disk manifest — the SAME
 * source {@code impact} uses), NOT the stale process-level {@code freshness} field. The reproduced lie: a
 * server that LOADED an existing index (without calling bindProject this process) serves {@code status:"ok"}
 * + real results + a contradictory {@code freshness:"NOT_INDEXED"} because the process field defaults to
 * NOT_INDEXED. These tests pin FRESH / STALE / NOT_INDEXED and the impact-agreement (US3).
 */
class FindUnreferencedFreshnessHonestyTest {

    @TempDir
    Path sourceProject;

    @TempDir
    Path loadedProject;

    private static final FindUnreferencedRequest NO_TEST =
            new FindUnreferencedRequest("no_test", null, null, null, null, null, null, null);

    private RetrievalService build(Path project) {
        return RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project);
    }

    private void writePom(Path project) throws Exception {
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId>"
                + "<artifactId>app</artifactId><version>1.0</version></project>");
    }

    @Test
    void loadedNonEmptyIndexReportsFreshNotTheStaleProcessNotIndexedField() throws Exception {
        // Setup: build a real, non-empty index on disk.
        writePom(loadedProject);
        build(loadedProject).indexProject(loadedProject);

        // A FRESH process that LOADED the existing index but never called bindProject: the process-level
        // freshness field stays "NOT_INDEXED" (the bug source) while status() honestly recomputes FRESH.
        RetrievalService loaded = build(loadedProject);
        loaded.loadStoredIndex(loadedProject);
        assertThat(loaded.status().freshness()).isEqualTo("FRESH"); // precondition: the honest verdict is FRESH.

        // Action.
        FindUnreferencedResult result = loaded.findUnreferenced(NO_TEST);

        // Verification: status ok AND the honest FRESH (NOT the contradictory NOT_INDEXED the old echo gave).
        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_OK);
        assertThat(result.freshness()).isEqualTo("FRESH");
        // RED-demo: the old code echoed the process field, which is NOT_INDEXED here.
        assertThat(result.freshness()).isNotEqualTo("NOT_INDEXED");
    }

    @Test
    void freshnessAgreesWithImpactForTheSameLoadedState() throws Exception {
        // US3/SC-002: find_unreferenced and impact derive freshness from the SAME status() source.
        writePom(loadedProject);
        build(loadedProject).indexProject(loadedProject);
        RetrievalService loaded = build(loadedProject);
        loaded.loadStoredIndex(loadedProject);

        FindUnreferencedResult fu = loaded.findUnreferenced(NO_TEST);
        ImpactResult impact = loaded.impact("java.class:com.example.App");

        // find_unreferenced emits the raw status string "FRESH"; impact maps the same FRESH verdict to CURRENT.
        assertThat(fu.freshness()).isEqualTo("FRESH");
        assertThat(impact.freshnessState()).isEqualTo(GenerationFreshnessState.CURRENT);
    }

    @Test
    void noBoundIndexReportsNotIndexedTheOnlyTrueNotIndexedCase() {
        // snapshot == null (nothing indexed) → the only honest NOT_INDEXED; preserved exactly.
        RetrievalService unbound = build(sourceProject); // never indexed.

        FindUnreferencedResult result = unbound.findUnreferenced(NO_TEST);

        assertThat(result.status()).isEqualTo(FindUnreferencedResult.STATUS_NOT_INDEXED);
        assertThat(result.freshness()).isEqualTo("NOT_INDEXED");
        // impact agrees: NOT_INDEXED.
        assertThat(unbound.impact("java.class:com.example.App").freshnessState())
                .isEqualTo(GenerationFreshnessState.NOT_INDEXED);
    }
}
