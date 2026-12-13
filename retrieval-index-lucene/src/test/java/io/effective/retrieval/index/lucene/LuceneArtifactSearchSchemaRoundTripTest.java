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

class LuceneArtifactSearchSchemaRoundTripTest {

    @Test
    void productionSourceLocationProducesFalseTestScopeFieldInDocument() {
        Document document = ArtifactSearchDocument.fromArtifact(
                artifact("java.class:com.example.Util", "java.class", "util", "Util", "com.example.Util",
                        "Util helper", "module/src/main/java/com/example/Util.java"),
                "generation-040");

        assertThat(document.get(LuceneIndexSchema.TEST_SCOPE)).isEqualTo("false");
    }

    @Test
    void srcTestJavaSourceLocationProducesTrueTestScopeFieldInDocument() {
        Document document = ArtifactSearchDocument.fromArtifact(
                artifact("java.class:com.example.UtilTest", "java.class", "util", "UtilTest", "com.example.UtilTest",
                        "UtilTest helper", "module/src/test/java/com/example/UtilTest.java"),
                "generation-040");

        assertThat(document.get(LuceneIndexSchema.TEST_SCOPE)).isEqualTo("true");
    }

    @Test
    void testJavaSourceLocationProducesTrueTestScopeFieldInDocument() {
        Document document = ArtifactSearchDocument.fromArtifact(
                artifact("java.class:foo.Bar", "java.class", "foo", "Bar", "foo.Bar",
                        "Bar fixture", "legacy/test/java/foo/Bar.java"),
                "generation-040");

        assertThat(document.get(LuceneIndexSchema.TEST_SCOPE)).isEqualTo("true");
    }

    @Test
    void testResourcesSourceLocationProducesTrueTestScopeFieldInDocument() {
        Document document = ArtifactSearchDocument.fromArtifact(
                artifact("java.class:com.example.FixtureUtil", "java.class", "fixture", "FixtureUtil",
                        "com.example.FixtureUtil", "FixtureUtil", "module/test-resources/fixture/FixtureUtil.java"),
                "generation-040");

        assertThat(document.get(LuceneIndexSchema.TEST_SCOPE)).isEqualTo("true");
    }

    @Test
    void misleadingPathWithTestSegmentInsideMainStaysFalse() {
        // A path like src/main/java/com/test/util/... must NOT be classified as
        // test-scope just because a /test/ segment appears.
        Document document = ArtifactSearchDocument.fromArtifact(
                artifact("java.class:com.test.util.Helper", "java.class", "util", "Helper", "com.test.util.Helper",
                        "Helper", "module/src/main/java/com/test/util/Helper.java"),
                "generation-040");

        assertThat(document.get(LuceneIndexSchema.TEST_SCOPE)).isEqualTo("false");
    }

    // Feature 154 (gate-3 CRITICAL): the springdata.repository fields (entityType/markerType/
    // baseRepositories/testScope/unresolvedReason) MUST survive the Lucene served-artifact round-trip
    // through BOTH the index→getById (fromArtifact→toArtifact) and the save (fromStoredFields) paths.

    private static Artifact springDataRepository(String entityType, boolean testScope,
            List<String> baseRepositories, String unresolvedReason) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("entityType", entityType);
        fields.put("markerType", "org.springframework.data.jpa.repository.JpaRepository");
        fields.put("baseRepositories", baseRepositories);
        fields.put("testScope", testScope);
        if (unresolvedReason != null) {
            fields.put("unresolvedReason", unresolvedReason);
        }
        Evidence evidence = new Evidence("spring-data-jpa", "src/main/java/com/x/QuoteRepository.java",
                4, 6, "interface QuoteRepository", "decl", Confidence.EXACT);
        return new Artifact("springdata.repository:com.x.QuoteRepository", "springdata.repository", "root",
                "QuoteRepository", "com.x.QuoteRepository", "summary", "QuoteRepository Quote",
                "src/main/java/com/x/QuoteRepository.java", Map.copyOf(fields), "spring-data-jpa",
                "generation-154", List.of(evidence));
    }

    @Test
    void springDataRepositoryFieldsRoundTripThroughIndexThenGetById() {
        Document indexed = ArtifactSearchDocument.fromArtifact(
                springDataRepository("com.x.Quote", false, List.of("com.x.BaseRepository"), null), "generation-154");
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);

        assertThat(served.fields().get("entityType")).isEqualTo("com.x.Quote");
        assertThat(served.fields().get("markerType"))
                .isEqualTo("org.springframework.data.jpa.repository.JpaRepository");
        assertThat(served.fields().get("testScope")).isEqualTo(false);
        assertThat(served.fields().get("baseRepositories")).isEqualTo(List.of("com.x.BaseRepository"));
        // unresolvedReason absent (resolved) → not present on the served artifact.
        assertThat(served.fields()).doesNotContainKey("unresolvedReason");
    }

    @Test
    void springDataRepositoryFieldsRoundTripThroughTheSavePath() {
        // The save() path re-writes every document via fromStoredFields(fromArtifact(...)).
        Document indexed = ArtifactSearchDocument.fromArtifact(
                springDataRepository("", true, List.of("com.x.A", "com.x.B"), "springdata.entity_unresolved"),
                "generation-154");
        Document rewritten = ArtifactSearchDocument.fromStoredFields(indexed);
        Artifact served = ArtifactSearchDocument.toArtifact(rewritten);

        assertThat(served.fields().get("entityType")).isEqualTo("");
        assertThat(served.fields().get("testScope")).isEqualTo(true);
        // baseRepositories list round-trips losslessly AND preserves walk order through the save path.
        assertThat(served.fields().get("baseRepositories")).isEqualTo(List.of("com.x.A", "com.x.B"));
        assertThat(served.fields().get("unresolvedReason")).isEqualTo("springdata.entity_unresolved");
    }

    @Test
    void aNonSpringDataArtifactGainsNoSpringDataFieldsOnRoundTrip() {
        // Drift-gate safety: a plain java.class artifact must round-trip byte-identically (no new keys).
        Document indexed = ArtifactSearchDocument.fromArtifact(
                artifact("java.class:com.example.Util", "java.class", "util", "Util", "com.example.Util",
                        "Util helper", "module/src/main/java/com/example/Util.java"),
                "generation-154");
        Artifact served = ArtifactSearchDocument.toArtifact(indexed);
        assertThat(served.fields()).doesNotContainKeys("entityType", "markerType", "baseRepositories",
                "testScope", "unresolvedReason");
    }

    @Test
    void nullSourceLocationDefaultsToFalseTestScope() {
        Document document = ArtifactSearchDocument.fromArtifact(
                artifact("foo:bar", "foo", "module", "bar", "foo.bar", "summary", null),
                "generation-040");

        assertThat(document.get(LuceneIndexSchema.TEST_SCOPE)).isEqualTo("false");
    }
}
