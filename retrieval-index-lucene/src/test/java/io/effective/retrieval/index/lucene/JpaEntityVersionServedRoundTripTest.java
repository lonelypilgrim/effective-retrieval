package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.lucene.document.Document;
import org.junit.jupiter.api.Test;

/**
 * Feature 122 (FR-009 / RC-003; 149/154/155 served-artifact gate lesson) — the three compact
 * {@code jpa.entity} version-band fields (versionBand/versionConfidence/frameworkDecisionId) stamped by the
 * jpa-hibernate plugin survive a REAL Lucene save→load through BOTH the index→getById
 * ({@code fromArtifact}→{@code toArtifact}) and the save ({@code fromStoredFields}) paths; a non-jpa.entity
 * artifact (no frameworkDecisionId marker) gains NO extra fields on restore (additive-zero drift).
 */
class JpaEntityVersionServedRoundTripTest {

    private static Artifact jpaEntity(String versionBand, String versionConfidence, String frameworkDecisionId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("versionBand", versionBand);
        fields.put("versionConfidence", versionConfidence);
        fields.put("frameworkDecisionId", frameworkDecisionId);
        Evidence evidence = new Evidence("jpa-hibernate", "src/main/java/com/example/Order.java", 12, 12,
                "@Entity", "JPA entity declaration", Confidence.HEURISTIC);
        return new Artifact("jpa.entity:com.example.Order", "jpa.entity",
                "src/main/java/com/example/Order.java", "Order", "com.example.Order",
                "JPA entity com.example.Order", "com.example Order entity",
                "src/main/java/com/example/Order.java", Map.copyOf(fields), "jpa-hibernate",
                "generation-122", List.of(evidence));
    }

    @Test
    void allThreeVersionFieldsRoundTripThroughIndexThenGetById() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                jpaEntity("jakarta", "INFERRED", "framework-decision:src/main/java/com/example/Order.java"),
                "generation-122");
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);

        assertThat(served.fields().get("versionBand")).isEqualTo("jakarta");
        assertThat(served.fields().get("versionConfidence")).isEqualTo("INFERRED");
        assertThat(served.fields().get("frameworkDecisionId"))
                .isEqualTo("framework-decision:src/main/java/com/example/Order.java");
    }

    @Test
    void allThreeVersionFieldsRoundTripThroughTheSavePath() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                jpaEntity("jakarta", "INFERRED", "framework-decision:src/main/java/com/example/Order.java"),
                "generation-122");
        Document rewritten = ArtifactSearchDocument.fromStoredFields(indexed);
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);

        assertThat(served.fields().get("versionBand")).isEqualTo("jakarta");
        assertThat(served.fields().get("versionConfidence")).isEqualTo("INFERRED");
        assertThat(served.fields().get("frameworkDecisionId"))
                .isEqualTo("framework-decision:src/main/java/com/example/Order.java");
    }

    @Test
    void aNonJpaArtifactGainsNoVersionFieldsOnRoundTrip() {
        // A db.table artifact never carries a frameworkDecisionId marker; the version block must not be
        // restored onto it (additive-zero drift on non-jpa.entity artifacts).
        Document indexed = ArtifactSearchDocument.fromArtifact(
                artifact("db.table:orders", "db.table", "schema", "orders", "orders",
                        "Orders table", "src/main/resources/db/changelog.xml"),
                "generation-122");
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);
        assertThat(served.fields())
                .doesNotContainKeys("versionBand", "versionConfidence", "frameworkDecisionId");
    }
}
