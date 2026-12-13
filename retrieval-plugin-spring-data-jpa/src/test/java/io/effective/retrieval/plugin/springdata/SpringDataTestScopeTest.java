package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T018 (US3, C-2 / item 16a) — the extractor walks BOTH main and test roots; a repository under a test
 * source root carries {@code testScope=true}; the same shape under a main root carries {@code testScope=false}.
 */
class SpringDataTestScopeTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    @Test
    void mainRootRepositoryIsTestScopeFalseAndTestRootRepositoryIsTestScopeTrue() {
        List<Artifact> artifacts = new SpringDataRepositoryExtractor().extract(FIXTURES.resolve("testscope"));

        Artifact main = repo(artifacts, "com.example.repo.SampleRepository");
        Artifact test = repo(artifacts, "com.example.repo.TestFixtureRepository");

        assertThat(main.fields().get("testScope")).isEqualTo(false);
        assertThat(test.fields().get("testScope")).isEqualTo(true);
        // Both resolve the same entity (cross-root index spans both — L-3 sanity).
        assertThat(main.fields().get("entityType")).isEqualTo("com.example.model.Sample");
        assertThat(test.fields().get("entityType")).isEqualTo("com.example.model.Sample");
    }

    private static Artifact repo(List<Artifact> artifacts, String fqn) {
        return artifacts.stream()
                .filter(a -> ("springdata.repository:" + fqn).equals(a.id()))
                .findFirst().orElseThrow(() -> new AssertionError("no springdata.repository for " + fqn));
    }
}
