package io.effective.retrieval.plugin.maven;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * T020 (FR-020) — two extraction passes over the SAME reactor produce identical artifact ids, link ids, AND
 * {@code scopes} ordering (no 130 erroneous collapse; walk-order-independent).
 */
class MavenDeterminismTest {

    private final MavenModuleArtifactExtractor artifactExtractor = new MavenModuleArtifactExtractor();
    private final MavenReactorReader reader = new MavenReactorReader();
    private final MavenReactorLinkExtractor linkExtractor = new MavenReactorLinkExtractor();

    private static final Path REACTOR3 = Path.of("src/test/resources", "reactor3");
    private static final Path SCOPEDUP = Path.of("src/test/resources", "scopedup");

    @Test
    void artifactAndLinkIdsAreIdenticalAcrossTwoPasses() {
        List<String> artifactsA = artifactIds(REACTOR3);
        List<String> artifactsB = artifactIds(REACTOR3);
        assertThat(artifactsB).isEqualTo(artifactsA);

        List<String> linksA = linkIds(REACTOR3);
        List<String> linksB = linkIds(REACTOR3);
        assertThat(linksB).isEqualTo(linksA);
    }

    @Test
    void scopesOrderingIsIdenticalAcrossTwoPasses() {
        Map<String, Object> scopesA = scopesById(SCOPEDUP);
        Map<String, Object> scopesB = scopesById(SCOPEDUP);
        assertThat(scopesB).isEqualTo(scopesA);
    }

    private List<String> artifactIds(Path root) {
        return artifactExtractor.extractWithDiagnostics(root).artifacts().stream().map(Artifact::id).toList();
    }

    private List<String> linkIds(Path root) {
        return linkExtractor.extract(reader.read(root)).links().stream().map(Link::id).toList();
    }

    private Map<String, Object> scopesById(Path root) {
        return linkExtractor.extract(reader.read(root)).links().stream()
                .filter(l -> l.type().equals("declares_dependency"))
                .collect(Collectors.toMap(Link::id, l -> l.fields().get("scopes")));
    }
}
