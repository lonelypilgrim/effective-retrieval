package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T017 (US3, item 8/9 + O-1 + M-2 negative) — non-Spring types named like markers, a same-simple-name
 * non-Spring {@code @RepositoryDefinition}, a plain {@code @Service}, and a stereotype-only {@code Repository}
 * extends MUST NOT mint a {@code springdata.repository}.
 */
class SpringDataRepositoryExtractorNegativeTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    private List<Artifact> extract(String fixture) {
        return new SpringDataRepositoryExtractor().extract(FIXTURES.resolve(fixture));
    }

    private static long repoCount(List<Artifact> artifacts) {
        return artifacts.stream().filter(a -> "springdata.repository".equals(a.kind())).count();
    }

    @Test
    void nonSpringRepositorySimpleNameIsRejectedByTheImportFqnGuard() {
        // AcmeRepository extends com.acme.Repository<Thing>; FakeRepoDef carries a non-Spring
        // @RepositoryDefinition; PlainService is a plain @Service. NONE mint a springdata.repository.
        List<Artifact> artifacts = extract("negative");
        assertThat(repoCount(artifacts)).isZero();
        assertThat(artifacts).noneMatch(a -> a.id().equals("springdata.repository:com.example.repo.AcmeRepository"));
        assertThat(artifacts).noneMatch(a -> a.id().equals("springdata.repository:com.example.repo.FakeRepoDef"));
    }

    @Test
    void stereotypeOnlyRepositoryExtendsIsNotDetected() {
        // M-2 negative: the only Repository-named import is org.springframework.stereotype.Repository
        // (the annotation), so a bare `extends Repository<Foo,Long>` is NOT the data marker.
        List<Artifact> artifacts = extract("stereotype");
        assertThat(artifacts).noneMatch(a ->
                a.id().equals("springdata.repository:com.example.repo.StereotypeOnlyRepository"));
        // Only the QuoteRepository (via JpaRepository) is detected in this fixture.
        assertThat(repoCount(artifacts)).isEqualTo(1);
    }
}
