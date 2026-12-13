package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

class LuceneArtifactSearchMetadataTest {
    @TempDir
    Path tempDir;

    @Test
    void getByIdReturnsStoredArtifactWithDisplayEvidenceAndGeneration() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        Artifact artifact = artifact("java.class:com.example.OrderService", "java.class", "orders",
                "OrderService", "com.example.OrderService", "order service",
                "src/main/java/com/example/OrderService.java:L7-L19");

        search.index(List.of(artifact), "generation-007");

        Artifact stored = search.getById("JAVA.CLASS:COM.EXAMPLE.ORDERSERVICE").orElseThrow();
        assertThat(stored.id()).isEqualTo("java.class:com.example.OrderService");
        assertThat(stored.name()).isEqualTo("OrderService");
        assertThat(stored.qualifiedName()).isEqualTo("com.example.OrderService");
        assertThat(stored.sourceLocation()).isEqualTo("src/main/java/com/example/OrderService.java:L7-L19");
        assertThat(stored.producer()).isEqualTo("test-fixture");
        assertThat(stored.generationId()).isEqualTo("generation-007");
        assertThat(stored.evidence()).hasSize(1);
        assertThat(stored.evidence().getFirst().sourcePath())
                .isEqualTo("src/main/java/com/example/OrderService.java:L7-L19");
    }

    @Test
    void currentGenerationIdUsesLatestExplicitBulkIndexGeneration() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifact("java.class:com.example.Legacy", "java.class", "orders",
                "Legacy", "com.example.Legacy", "legacy", "src/main/java/Legacy.java:L1-L3")), "generation-old");

        search.index(List.of(artifact("java.class:com.example.Current", "java.class", "orders",
                "Current", "com.example.Current", "current", "src/main/java/Current.java:L1-L3")), "generation-new");

        assertThat(search.currentGenerationId()).contains("generation-new");
        assertThat(search.search("current", null, null, DEFAULT_CONTROLS))
                .extracting(result -> result.artifactId() + "#" + result.rank())
                .containsExactly("java.class:com.example.Current#1");
    }

    @Test
    void currentGenerationIdSurvivesSaveLoadRoundTrip() {
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(artifact("spring.bean:orderService", "spring.bean", "orders",
                "orderService", "com.example.OrderService", "order service",
                "src/main/resources/spring/orders.xml:L4-L8")), "generation-persisted");
        original.save(tempDir);

        LuceneArtifactSearch loaded = new LuceneArtifactSearch();
        loaded.load(tempDir);

        assertThat(loaded.currentGenerationId()).contains("generation-persisted");
        assertThat(loaded.getById("spring.bean:orderservice").orElseThrow().generationId())
                .isEqualTo("generation-persisted");
    }

    @Test
    void springDataRepositoryFieldsSurviveTheRealIndexSaveLoadGetByIdFlow() {
        // Feature 154 (gate-3 CRITICAL) — the exact runtime flow the flow-continuity test exercises:
        // index() (fromArtifact) → save() (fromStoredFields) → load() → getById (toArtifact).
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("entityType", "com.fixture.model.Quote");
        fields.put("markerType", "org.springframework.data.jpa.repository.JpaRepository");
        fields.put("baseRepositories", List.of());
        fields.put("testScope", false);
        fields.put("architecturalRole", "role.repository");
        Evidence evidence = new Evidence("spring-data-jpa", "src/main/java/com/fixture/repo/QuoteRepository.java",
                5, 7, "interface QuoteRepository", "decl", Confidence.EXACT);
        Artifact repository = new Artifact("springdata.repository:com.fixture.repo.QuoteRepository",
                "springdata.repository", "root", "QuoteRepository", "com.fixture.repo.QuoteRepository",
                "summary", "QuoteRepository Quote", "src/main/java/com/fixture/repo/QuoteRepository.java",
                Map.copyOf(fields), "spring-data-jpa", "generation-154", List.of(evidence));

        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(repository), "generation-154");
        original.save(tempDir);

        LuceneArtifactSearch loaded = new LuceneArtifactSearch();
        loaded.load(tempDir);
        Artifact served = loaded.getById("springdata.repository:com.fixture.repo.QuoteRepository").orElseThrow();

        assertThat(served.fields().get("entityType")).isEqualTo("com.fixture.model.Quote");
        assertThat(served.fields().get("markerType"))
                .isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(served.fields().get("testScope")).isEqualTo(false);
        assertThat(served.fields().get("architecturalRole")).isEqualTo("role.repository");
    }
}
