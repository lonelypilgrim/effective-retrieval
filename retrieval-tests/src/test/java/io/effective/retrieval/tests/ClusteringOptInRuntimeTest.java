package io.effective.retrieval.tests;

import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 068/069 — end-to-end proof that the production composition root
 * ({@link RetrievalRuntimeFactory}, used by both CLI and MCP) now WIRES the clustering step (068) but
 * runs it OPT-IN (069): a default index produces no cluster snapshot; {@code clustering.enabled: true}
 * produces one; disabling after an enabled run removes the stale snapshot. (069 reverted 068's
 * default-ON policy after it caused a large-monolith index-time regression.)
 */
class ClusteringOptInRuntimeTest {

    @Test
    void defaultIndexDoesNotClusterWhenNotOptedIn(@TempDir Path projectRoot) throws IOException {
        writeLinkedJavaFixture(projectRoot);

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);

        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot)))
                .as("clustering is opt-in: a default index writes no cluster snapshot")
                .isFalse();
    }

    @Test
    void clusteringEnabledFlagProducesAClusterSnapshot(@TempDir Path projectRoot) throws IOException {
        writeLinkedJavaFixture(projectRoot);
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n");

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.indexProject(projectRoot);

        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot)))
                .as("clustering.enabled=true opts the project into clustering")
                .isTrue();
    }

    @Test
    void disablingAfterAnEnabledIndexRemovesTheStaleSnapshot(@TempDir Path projectRoot) throws IOException {
        writeLinkedJavaFixture(projectRoot);
        // Opt in and index → snapshot present.
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: true\n");
        RetrievalRuntimeFactory.localDefault().create(projectRoot).indexProject(projectRoot);
        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot))).isTrue();

        // Opt back out and re-index → the stale snapshot is removed so reads return not_indexed.
        Files.writeString(projectRoot.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  clustering:\n    enabled: false\n");
        RetrievalRuntimeFactory.localDefault().create(projectRoot).indexProject(projectRoot);

        assertThat(Files.exists(IndexingCoordinator.clusterSnapshotPath(projectRoot)))
                .as("disabling clustering removes a stale snapshot from a prior enabled index")
                .isFalse();
    }

    private static void writeLinkedJavaFixture(Path projectRoot) throws IOException {
        write(projectRoot, "src/main/java/com/acme/Repo.java",
                "package com.acme;\npublic class Repo {\n    public String load() { return \"x\"; }\n}\n");
        write(projectRoot, "src/main/java/com/acme/Service.java",
                "package com.acme;\npublic class Service {\n    private final Repo repo = new Repo();\n"
                        + "    public String run() { return repo.load(); }\n}\n");
    }

    private static void write(Path projectRoot, String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
