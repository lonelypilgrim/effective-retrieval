package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T023 (US1, item 17, FR-016) — two extraction passes over the same fixture produce IDENTICAL artifact ids,
 * link ids, and {@code baseRepositories} walk order; the artifacts are not erroneously collapsed.
 */
class SpringDataDeterminismTest {

    private final SpringDataLinkExtractor linkExtractor = new SpringDataLinkExtractor();

    @Test
    void artifactAndLinkIdsAndBaseRepositoryOrderAreIdenticalAcrossTwoPasses() {
        List<String> firstArtifacts = artifactIds("customrepo");
        List<String> secondArtifacts = artifactIds("customrepo");
        assertThat(secondArtifacts).isEqualTo(firstArtifacts);

        List<String> firstLinks = linkIds("directrepo");
        List<String> secondLinks = linkIds("directrepo");
        assertThat(secondLinks).isEqualTo(firstLinks);

        // baseRepositories walk order is stable.
        Artifact order = new SpringDataRepositoryExtractor()
                .extract(java.nio.file.Path.of("src/test/resources/fixtures/customrepo")).stream()
                .filter(a -> "springdata.repository:com.example.repo.OrderRepository".equals(a.id()))
                .findFirst().orElseThrow();
        assertThat(order.fields().get("baseRepositories"))
                .isEqualTo(List.of("com.example.base.BaseRepository"));
    }

    @Test
    void noDuplicateArtifactIdsWithinAPass() {
        List<String> ids = artifactIds("directrepo");
        assertThat(ids).doesNotHaveDuplicates();
    }

    private static List<String> artifactIds(String fixture) {
        return new SpringDataRepositoryExtractor()
                .extract(java.nio.file.Path.of("src/test/resources/fixtures/" + fixture)).stream()
                .map(Artifact::id).toList();
    }

    private List<String> linkIds(String fixture) {
        List<Artifact> artifacts = SpringDataFixtureArtifacts.allFor(fixture);
        return linkExtractor.extract(artifacts, d -> { }).stream().map(Link::id).toList();
    }
}
