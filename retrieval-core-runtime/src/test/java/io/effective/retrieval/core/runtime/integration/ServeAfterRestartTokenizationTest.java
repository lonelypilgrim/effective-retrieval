package io.effective.retrieval.core.runtime.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 351 (FR-012, serve-path leg) — the oracle this feature shipped without, and the reason the
 * final review returned BLOCK.
 *
 * <p><b>The defect.</b> {@code RetrievalRuntimeFactory.create} constructs the
 * {@code LuceneArtifactSearch} and never configures it. The only two production {@code configure}
 * calls live inside {@code IndexingCoordinator.commitToLucene} — so they run during an index RUN and
 * never on a process that merely SERVES. Every {@code load()} therefore compared the on-disk
 * tokenization stamp against the built-in default instead of against the profile, and an
 * identifier-aware index could not be opened by a second process at all. The refusal even claimed
 * "the active profile selects legacy" while the profile selected identifier-aware, because the serve
 * path had never read the profile.
 *
 * <p>The published quickstart therefore looped forever: enable the mode, index, search in a new
 * shell, get refused, follow the advice to re-index, get the identical index and the identical
 * refusal.
 *
 * <p><b>Why nothing caught it.</b> Every other test in the feature builds and reads through ONE
 * {@code LuceneArtifactSearch} that has necessarily been configured, so the instance already agrees
 * with the stamp and {@code load()} is satisfied trivially. Gate B could not reach it either: its
 * harness drives a single long-lived server that indexes and searches in-process. The bug lived
 * exactly in the gap between "the instance that wrote the index" and "an instance that did not" —
 * and nothing in the suite or the measurement harness ever created the second one.
 *
 * <p>So this test creates a SECOND {@code RetrievalService} over the same project root, which is
 * what a restarted MCP server and a fresh {@code er search} both are.
 */
class ServeAfterRestartTokenizationTest {

    @TempDir
    Path projectRoot;

    private void writeProject(String tokenization) throws IOException {
        write(projectRoot.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion>
                <groupId>t</groupId><artifactId>t</artifactId><version>1</version></project>
                """);
        write(projectRoot.resolve("src/main/java/com/acme/ContainerSearchService.java"), """
                package com.acme;
                public class ContainerSearchService {
                    public void handle() { }
                }
                """);
        write(projectRoot.resolve("retrieval-profile.yml"), """
                pluginSettings:
                  search:
                    tokenization: %s
                """.formatted(tokenization));
    }

    @Test
    void aSecondServiceOpensAnIndexTheFirstBuiltUnderIdentifierAware() throws Exception {
        writeProject("identifier-aware");
        RetrievalService indexer = RetrievalRuntimeFactory.withPlugins(List.of()).create(projectRoot);
        RetrievalStatus indexed = indexer.indexProject(projectRoot);
        assertThat(indexed.artifactGenerationId()).startsWith("generation-");

        // The restart. A brand-new service over the same workspace — nothing configured it, exactly
        // as in production.
        RetrievalService server = RetrievalRuntimeFactory.withPlugins(List.of()).create(projectRoot);
        RetrievalStatus bound = server.loadStoredIndex(projectRoot);

        assertThat(bound.freshness())
                .as("a restarted server must be able to open its own identifier-aware index; "
                        + "INCOMPATIBLE here is the pre-fix behaviour")
                .isNotEqualTo("INCOMPATIBLE");
        assertThat(bound.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
    }

    /**
     * The legacy half, so the assertion above cannot pass by the stamp check having been disabled
     * rather than by the serve path learning to read the profile.
     */
    @Test
    void aSecondServiceStillOpensALegacyIndexUnderALegacyProfile() throws Exception {
        writeProject("legacy");
        RetrievalService indexer = RetrievalRuntimeFactory.withPlugins(List.of()).create(projectRoot);
        RetrievalStatus indexed = indexer.indexProject(projectRoot);

        RetrievalService server = RetrievalRuntimeFactory.withPlugins(List.of()).create(projectRoot);
        RetrievalStatus bound = server.loadStoredIndex(projectRoot);

        assertThat(bound.freshness()).isNotEqualTo("INCOMPATIBLE");
        assertThat(bound.artifactGenerationId()).isEqualTo(indexed.artifactGenerationId());
    }

    /**
     * Final review M4: nothing asserted that {@code IndexingCoordinator} actually threads
     * {@code resolveTokenizationMode(profile)} into {@code ProfileInputHash.compute}. Every hash test
     * calls {@code compute} directly with a literal, so replacing that argument with a constant would
     * have failed no test — the unit tests prove the hash RESPONDS to the mode, not that the
     * coordinator ever GIVES it the mode.
     *
     * <p>Asserted by flipping ONLY the mode and re-indexing. Both assertions below are load-bearing,
     * and it is worth being precise about which one does the work, because the obvious story is not
     * quite the whole story: if the mode were not threaded into the fingerprint, the run would take
     * the INCREMENTAL branch, whose {@code configure} still validates the stamp — so it would throw
     * and the generation would come back null rather than equal. A null still satisfies
     * {@code isNotEqualTo}, so the first assertion alone would pass for the wrong reason. The second
     * assertion — that the resulting index is loadable and not {@code INCOMPATIBLE} — is what
     * distinguishes "a full rebuild happened" from "the run blew up". Keep both.
     */
    @Test
    void changingOnlyTheModeForcesARebuildThroughTheRealCoordinator() throws Exception {
        writeProject("legacy");
        RetrievalService first = RetrievalRuntimeFactory.withPlugins(List.of()).create(projectRoot);
        String legacyGeneration = first.indexProject(projectRoot).artifactGenerationId();

        // The ONLY change: the profile's tokenization value. No source file is touched.
        writeProfileOnly("identifier-aware");
        RetrievalService second = RetrievalRuntimeFactory.withPlugins(List.of()).create(projectRoot);
        String awareGeneration = second.indexProject(projectRoot).artifactGenerationId();

        assertThat(awareGeneration)
                .as("a mode change must move the indexing-input fingerprint and force a full rebuild")
                .isNotEqualTo(legacyGeneration);
        assertThat(second.loadStoredIndex(projectRoot).freshness()).isNotEqualTo("INCOMPATIBLE");
    }

    private void writeProfileOnly(String tokenization) throws IOException {
        write(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  search:\n    tokenization: " + tokenization + "\n");
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
