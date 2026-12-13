package io.effective.retrieval.tests.springdata;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.ServiceLoader;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * T034 (US4, item 20 / SC-009) — assume-gated second-corpus probe over the LOCAL FanHub Spring Boot backend
 * ({@code ~/projects/FanHub/java/backend}); SKIPPED when absent. The five repositories
 * (Quote/User/Show/Character/Episode, each {@code extends JpaRepository<Entity, Long>}) must mint exactly 5
 * {@code springdata.repository} ({@code testScope=false}) and 5 EXACT {@code repository_for_entity} links to
 * the jakarta {@code @Entity} model classes — OR, if jpa-hibernate does not index the Lombok {@code @Data}
 * entities, the HONEST repos-without-entity-links assertion is recorded. The source tree is copied into a
 * TempDir before indexing so FanHub is not polluted; no FanHub source is committed.
 */
class FanHubSpringDataProbeTest {

    private static final Path FANHUB = Path.of(
            System.getProperty("er.fanhub.root", System.getProperty("user.home") + "/projects/FanHub/java/backend"));

    @TempDir
    Path projectRoot;

    @Test
    void fanHubMintsFiveRepositoriesAndFiveRepositoryForEntityLinksOrTheHonestFallback() throws Exception {
        assumeTrue(Files.isDirectory(FANHUB.resolve("src/main/java")),
                "FanHub corpus not present — skipping (local second-corpus probe)");

        copyTree(FANHUB.resolve("src/main/java"), projectRoot.resolve("src/main/java"));
        index();

        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        var snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        List<Artifact> artifacts = new ArrayList<>();
        snapshot.artifacts().forEach(artifacts::add);

        List<Artifact> repositories = artifacts.stream()
                .filter(a -> "springdata.repository".equals(a.kind()))
                .filter(a -> !Boolean.TRUE.equals(a.fields().get("testScope")))
                .sorted(Comparator.comparing(Artifact::id))
                .toList();
        // EXACTLY 5 repositories (the count gate, scoped to testScope=false).
        assertThat(repositories).extracting(Artifact::name)
                .containsExactlyInAnyOrder("CharacterRepository", "EpisodeRepository", "QuoteRepository",
                        "ShowRepository", "UserRepository");

        List<Link> repositoryForEntity = new ArrayList<>();
        for (Artifact repository : repositories) {
            snapshot.linksFrom(repository.id()).forEach(l -> {
                if ("repository_for_entity".equals(l.type())) {
                    repositoryForEntity.add(l);
                }
            });
        }

        // jpa-hibernate parses @Entity/@Table Lombok-agnostically (gate-2 judged the entity-indexing path
        // TRUE), so all 5 repository_for_entity links SHOULD land. If a @Data entity is not indexed, the
        // honest fallback is the repo-without-entity-link case; assert one of the two HONESTLY.
        if (repositoryForEntity.size() == 5) {
            assertThat(repositoryForEntity).extracting(Link::targetId)
                    .allMatch(id -> id.startsWith("jpa.entity:com.fanhub.model."));
            assertThat(repositoryForEntity).extracting(Link::confidence)
                    .allMatch(c -> "EXACT".equals(c.name()));
        } else {
            // Honest fallback (finding 6): at least the repositories are present; but a partial-link
            // regression must NOT silently pass. Re-run the REAL link extractor over the same snapshot
            // artifacts to capture diagnostics, then assert that EVERY repository missing a
            // repository_for_entity link is accounted for by a recorded springdata.entity_unresolved
            // diagnostic (the entity resolved but was not an indexed jpa.entity, or was unresolvable).
            assertThat(repositoryForEntity.size())
                    .as("FanHub repository_for_entity links (honest count; expected 5 if jpa.entity indexed)")
                    .isLessThan(5);

            List<io.effective.retrieval.core.api.model.Diagnostic> diagnostics = new ArrayList<>();
            new io.effective.retrieval.plugin.springdata.SpringDataLinkExtractor()
                    .extract(artifacts, diagnostics::add);
            List<String> linkedSources = repositoryForEntity.stream()
                    .map(Link::sourceId).toList();
            List<Artifact> missing = repositories.stream()
                    .filter(repo -> !linkedSources.contains(repo.id()))
                    .toList();
            assertThat(missing)
                    .as("every repository without a repository_for_entity link must be a recorded miss")
                    .isNotEmpty();
            for (Artifact repo : missing) {
                String entitySimpleName = String.valueOf(repo.fields().getOrDefault("entityType", ""));
                assertThat(diagnostics)
                        .as("repository " + repo.id() + " missing a link must record entity_unresolved")
                        .anyMatch(d -> "springdata.entity_unresolved".equals(d.code())
                                && (entitySimpleName.isEmpty()
                                        || d.message().contains(entitySimpleName)
                                        || d.message().contains(repo.name())));
            }
        }
    }

    private void index() {
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins()).index(projectRoot);
    }

    private List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    private static void copyTree(Path source, Path target) throws Exception {
        try (Stream<Path> stream = Files.walk(source)) {
            for (Path path : stream.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else if (path.toString().endsWith(".java")) {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination);
                }
            }
        }
    }
}
