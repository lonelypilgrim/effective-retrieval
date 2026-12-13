package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (T061, TQ-008, FR-025a) — every syntactic form the recognisers accept survives the
 * byte-scan needles.
 *
 * <p><b>The defect this exists for.</b> The extractors match an annotation's LAST NAME SEGMENT
 * ({@code annotation.getName().getIdentifier()}), so all four of these are recognised:
 *
 * <pre>
 *   {@literal @}Scheduled(...)                                        // plain
 *   {@literal @}org.springframework.scheduling.annotation.Scheduled   // fully qualified
 *   {@literal @} Scheduled(...)                                       // legal, rare
 * </pre>
 *
 * The source branch needled on the literal {@code "@Scheduled"}, which occurs in the first form
 * only. On a corpus that writes annotations fully qualified, that silently drops every one of them —
 * a fact loss with no diagnostic, introduced by a change whose entire purpose was to be
 * output-neutral. Needling on the bare identifier covers all three forms plus the import line.
 */
class NeedleFormParityTest {

    @TempDir
    Path projectRoot;

    @Test
    void aFullyQualifiedAnnotationIsStillExtracted() throws IOException {
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>forms</artifactId><version>1</version></project>
                """);
        // No imports at all: every annotation is written fully qualified, so the only occurrence of
        // each simple name is inside a dotted type name.
        write("src/main/java/app/Jobs.java", """
                package app;

                public class Jobs {
                    @org.springframework.scheduling.annotation.Scheduled(cron = "0 0 3 * * *")
                    public void nightly() {
                    }
                }
                """);
        write("src/main/java/app/Beans.java", """
                package app;

                @org.springframework.stereotype.Service
                public class Beans {
                }
                """);

        GraphSnapshot snapshot = index();

        assertThat(snapshot.artifacts()).extracting(Artifact::kind)
                .as("a fully-qualified @Scheduled is recognised by the extractor, so the needle must "
                        + "not be the thing that hides it")
                .contains("scheduling.scheduled_method");
        assertThat(snapshot.artifacts()).extracting(Artifact::kind)
                .as("likewise a fully-qualified @Service")
                .contains("spring.bean");
    }

    @Test
    void anAnnotationWrittenWithWhitespaceAfterTheAtSignIsStillExtracted() throws IOException {
        // Legal Java, vanishingly rare, and invisible to an "@Scheduled" needle. Included because
        // "almost sound" is the class of silent loss this feature exists to remove, not add.
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>forms</artifactId><version>1</version></project>
                """);
        write("src/main/java/app/Spaced.java", """
                package app;

                import org.springframework.scheduling.annotation.Scheduled;

                public class Spaced {
                    @ Scheduled(cron = "0 0 4 * * *")
                    public void nightly() {
                    }
                }
                """);

        assertThat(index().artifacts()).extracting(Artifact::kind)
                .contains("scheduling.scheduled_method");
    }

    @Test
    void aFileWithNoMentionAtAllProducesNothing() throws IOException {
        // HONESTY NOTE (final review, I8): this case does NOT observe the skip. A plain file yields no
        // framework artifacts with the needle, without it, and with a needle hard-wired to skip
        // everything, so it cannot fail for the reason its name suggests. It is kept as an
        // end-to-end sanity check and explicitly is NOT the pin for skip behaviour — that is
        // ScheduledOversizedRefusalTest (which asserts bytesRead == 0) and the per-plugin
        // *NeedleSkipTest classes (which assert parse-cache occupancy).
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>x</groupId>
                <artifactId>forms</artifactId><version>1</version></project>
                """);
        write("src/main/java/app/Plain.java", """
                package app;

                public class Plain {
                    public int add(int a, int b) {
                        return a + b;
                    }
                }
                """);

        assertThat(index().artifacts()).extracting(Artifact::kind)
                .doesNotContain("scheduling.scheduled_method", "spring.bean", "jpa.entity");
    }

    private GraphSnapshot index() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
