package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class LiveCommitGenerationTest {
    @TempDir Path workspace;

    @Test
    void onlyTheCurrentLiveCommitAuthorizesAnIdentityAcrossRebuilds() {
        var writer = new LuceneArtifactSearch();
        var reader = new LuceneArtifactSearch();
        try {
            writer.indexFullRebuildToWorkspace(workspace, List.of(), "g1");
            reader.load(workspace);
            assertThat(reader.currentGenerationId()).contains("g1");
            assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace)).contains("g1");
            assertThat(LuceneArtifactSearch.bundleCommitGeneration(workspace)).contains("g1");

            writer.indexFullRebuildToWorkspace(workspace, List.of(), "g2");

            assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace)).contains("g2");
            assertThat(LuceneArtifactSearch.bundleCommitGeneration(workspace)).contains("g2");
        } finally {
            reader.close();
            writer.close();
        }
    }

    @Test
    void stagedCommitIsNotAdoptedWhenTheLiveDirectoryIsAbsent() throws Exception {
        var writer = new LuceneArtifactSearch();
        Path live = workspace.resolve("lucene/artifacts");
        Path staged = live.resolveSibling("artifacts.tmp.unpublished");
        try {
            writer.indexFullRebuildToWorkspace(workspace, List.of(), "candidate");
        } finally {
            writer.close();
        }
        Files.move(live, staged);

        assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace)).isEmpty();
        assertThat(LuceneArtifactSearch.bundleCommitGeneration(workspace)).isEmpty();
        var reader = new LuceneArtifactSearch();
        try {
            reader.loadLive(workspace);
            assertThat(reader.currentGenerationId()).isEmpty();
        } finally {
            reader.close();
        }
        assertThat(live).doesNotExist();
        assertThat(staged).isDirectory();
    }

    @Test
    void bundleCommitRequiresEachReferencedFileWithoutFollowingLinks() throws Exception {
        Path live = Files.createDirectories(workspace.resolve("lucene/artifacts"));
        var artifact = new Artifact("java.class:Alpha", "java.class",
                "root", "Alpha", "Alpha", "Alpha", "Alpha", "Alpha.java:L1-L1", Map.of(),
                "fixture", "g1", List.of(new Evidence(
                        "fixture", "Alpha.java", 1, 1, "class Alpha", "fixture",
                        Confidence.EXACT)));
        ArtifactSearchIndexFixture.write(live, "g1", List.of(artifact));
        assertThat(LuceneArtifactSearch.bundleCommitGeneration(workspace)).contains("g1");

        Path segment;
        try (var members = Files.list(live)) {
            segment = members.filter(file -> file.getFileName().toString().endsWith(".cfs"))
                    .findFirst().orElseThrow();
        }
        Path moved = Files.move(segment, workspace.resolve("retained-segment"));
        assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace)).contains("g1");
        assertThat(LuceneArtifactSearch.bundleCommitGeneration(workspace)).isEmpty();
        Files.createSymbolicLink(segment, moved);
        assertThat(LuceneArtifactSearch.bundleCommitGeneration(workspace)).isEmpty();
        assertThat(Files.isSymbolicLink(segment)).isTrue();
    }

    @Test
    void corruptCommitCannotSupplyAnIdentityOrTriggerRecovery() throws Exception {
        Path live = Files.createDirectories(workspace.resolve("lucene/artifacts"));
        Path segments = Files.writeString(live.resolve("segments_1"), "incomplete");

        assertThat(LuceneArtifactSearch.liveCommitGeneration(workspace)).isEmpty();
        assertThat(LuceneArtifactSearch.bundleCommitGeneration(workspace)).isEmpty();
        assertThat(Files.readString(segments)).isEqualTo("incomplete");
    }
}
