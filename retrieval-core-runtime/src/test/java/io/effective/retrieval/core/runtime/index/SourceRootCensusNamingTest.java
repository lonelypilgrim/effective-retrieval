package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 349 (T006) — the predicted-origin column, derived from the NAMING question only.
 *
 * <p><b>It must not call {@code resolve()}</b> (FR-001c-2). Deriving the prediction from the
 * resolver would make rule (50), SC-004(c) and SC-011(b) compare the resolver against itself — a
 * guard that cannot fail. The three fixtures below are the shapes the plan gate named, and the
 * FR-010a row is the one a naive "is it in a &lt;modules&gt; chain?" reading gets wrong.
 */
class SourceRootCensusNamingTest {

    @TempDir
    Path root;

    @Test
    void aRootPomWithNoModulesNamesItsOwnFourDirectories() throws Exception {
        // FR-010a. This project appears in NO <modules> chain, so chain-membership alone would
        // predict filesystem-complement while the detector attaches maven-inferred.
        write("pom.xml", "<project><artifactId>solo</artifactId></project>");
        mkdirs("src/main/java", "src/test/java");

        assertThat(SourceRootCensus.predictedOrigin(root, "src/main/java")).isEqualTo("maven-inferred");
        assertThat(SourceRootCensus.predictedOrigin(root, "src/test/java")).isEqualTo("maven-inferred");
    }

    @Test
    void anAggregatorRootsOwnDirectoriesAreLeftToTheComplement() throws Exception {
        // FR-010b, deliberately the opposite answer from the case above.
        write("pom.xml", "<project><modules><module>child</module></modules></project>");
        write("child/pom.xml", "<project><artifactId>child</artifactId></project>");
        mkdirs("src/main/java", "child/src/main/java");

        assertThat(SourceRootCensus.predictedOrigin(root, "src/main/java"))
                .isEqualTo("filesystem-complement");
        assertThat(SourceRootCensus.predictedOrigin(root, "child/src/main/java"))
                .isEqualTo("maven-inferred");
    }

    @Test
    void aSettingsNamedModuleIsGradleInferredIncludingItsTestDirectory() throws Exception {
        write("settings.gradle", "include \"svc\"\n");
        mkdirs("svc/src/main/java", "svc/src/test/java");

        assertThat(SourceRootCensus.predictedOrigin(root, "svc/src/main/java"))
                .isEqualTo("gradle-inferred");
        assertThat(SourceRootCensus.predictedOrigin(root, "svc/src/test/java"))
                .isEqualTo("gradle-inferred");
    }

    @Test
    void anIncludeResolvesAgainstItsOwnSettingsFileDirectory() throws Exception {
        // The spec-gate Critical, in the census's own derivation: a settings file at sub/ names
        // sub/a/b, never <root>/a/b.
        write("sub/settings.gradle", "include \":a:b\"\n");
        mkdirs("sub/a/b/src/main/java");
        mkdirs("a/b/src/main/java");

        assertThat(SourceRootCensus.predictedOrigin(root, "sub/a/b/src/main/java"))
                .isEqualTo("gradle-inferred");
        assertThat(SourceRootCensus.predictedOrigin(root, "a/b/src/main/java"))
                .isEqualTo("filesystem-complement");
    }

    @Test
    void aComponentLayoutDirectoryIsComponentInferred() throws Exception {
        mkdirs("framework/entity/src/main/java", "applications/order/src/main/java");

        assertThat(SourceRootCensus.predictedOrigin(root, "framework/entity/src/main/java"))
                .isEqualTo("component-inferred");
        assertThat(SourceRootCensus.predictedOrigin(root, "applications/order/src/main/java"))
                .isEqualTo("component-inferred");
    }

    @Test
    void aDirectoryReachedByNoNameAtAllIsTheComplement() throws Exception {
        mkdirs("orphan/src/main/java");

        assertThat(SourceRootCensus.predictedOrigin(root, "orphan/src/main/java"))
                .isEqualTo("filesystem-complement");
    }

    @Test
    void mavenOutranksGradleOnTheSameDirectory() throws Exception {
        // FR-011's total order, applied inside the naming derivation.
        write("pom.xml", "<project><modules><module>both</module></modules></project>");
        write("settings.gradle", "include \"both\"\n");
        mkdirs("both/src/main/java");

        assertThat(SourceRootCensus.predictedOrigin(root, "both/src/main/java"))
                .isEqualTo("maven-inferred");
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void mkdirs(String... relative) throws Exception {
        for (String path : relative) {
            Files.createDirectories(root.resolve(path));
        }
    }
}
