package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.liquibase.LiquibaseRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin;
import io.effective.retrieval.tests.RuntimeEntrypointFixture;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T040, O2-HARD/SC-005/FR-019) — CLEAN-NEGATIVE drift gate. A freshly-indexed corpus using NONE
 * of the targeted idioms (no MyBatis statements, no Spring XML beans, no Liquibase changesets, no @Generated)
 * emits ZERO constraints across every indexed artifact — even with all four plugins loaded (framework rules
 * auto-suppress when the producing plugin emitted no facts).
 */
class NegativeConstraintsCleanNegativeTest {

    @TempDir
    Path projectRoot;

    @Test
    void plainJavaCorpusEmitsZeroConstraintsOnEverySubject() throws Exception {
        RuntimeEntrypointFixture fixture = RuntimeEntrypointFixture.at(projectRoot);
        fixture.writeFile("src/main/java/com/acme/Calculator.java", """
                package com.acme;
                public class Calculator {
                    public int add(int a, int b) { return a + b; }
                    public int sub(int a, int b) { return a - b; }
                }
                """);
        fixture.writeFile("src/main/java/com/acme/Greeter.java", """
                package com.acme;
                public class Greeter {
                    public String hello(String who) { return "hi " + who; }
                }
                """);

        IndexingManifest manifest = new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), List.of(
                        new JavaSourceRetrievalPlugin(), new MyBatisRetrievalPlugin(),
                        new SpringBeansRetrievalPlugin(), new LiquibaseRetrievalPlugin()))
                .index(projectRoot);
        assertThat(manifest.artifactCount()).isPositive();

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        NegativeConstraintsReadModel readModel = new NegativeConstraintsReadModel();

        int subjects = 0;
        for (Artifact artifact : snapshot.artifacts()) {
            NegativeConstraintsBlock block = readModel.compose(snapshot, artifact,
                    NegativeConstraintsConfig.DEFAULT, null, null);
            assertThat(block.clean())
                    .as("clean-negative: " + artifact.id() + " yields " + block.constraints())
                    .isTrue();
            assertThat(block.constraints())
                    .as("clean-negative: " + artifact.id())
                    .isEmpty();
            subjects++;
        }
        assertThat(subjects).as("the clean corpus indexed some subjects").isGreaterThan(0);
    }
}
