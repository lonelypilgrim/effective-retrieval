package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T019 (US1, item 1) — the re-parse-light extractor parses the {@code *.java} tree DIRECTLY, so it mints
 * {@code springdata.repository} regardless of whether java-source / jpa-hibernate ran first. It depends on
 * NO other plugin's artifacts to mint (resolving the gate-1 C1 SPI/ordering hazard).
 */
class SpringDataSpiOrderingTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures");

    @Test
    void extractorMintsFromTheJavaTreeWithoutAnyOtherPluginArtifacts() {
        // No ExtractionContext seeded with java-source/jpa-hibernate artifacts — the extractor reads only
        // the *.java headers and still mints the repository.
        List<Artifact> artifacts = new SpringDataRepositoryExtractor().extract(FIXTURES.resolve("directrepo"));
        assertThat(artifacts.stream().filter(a -> "springdata.repository".equals(a.kind())))
                .extracting(Artifact::id)
                .contains("springdata.repository:com.example.repo.PatientRepository");
    }

    @Test
    void twoExtractionPassesYieldIdenticalArtifactIdsInIdenticalOrder() {
        SpringDataRepositoryExtractor extractor = new SpringDataRepositoryExtractor();
        List<String> first = extractor.extract(FIXTURES.resolve("directrepo")).stream().map(Artifact::id).toList();
        List<String> second = extractor.extract(FIXTURES.resolve("directrepo")).stream().map(Artifact::id).toList();
        assertThat(second).isEqualTo(first);
    }
}
