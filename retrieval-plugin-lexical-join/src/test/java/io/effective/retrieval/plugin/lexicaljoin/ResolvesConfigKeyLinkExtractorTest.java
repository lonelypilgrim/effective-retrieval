package io.effective.retrieval.plugin.lexicaljoin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 287 (AC-003/AC-004/AC-007/AC-021, FR-004/FR-005/FR-006) — {@code java.method} -&gt;
 * {@code config.property} join. Unique key fires exactly one link with exact ids/line/band; ambiguous
 * (2+) or zero matches emit ZERO; a common-token literal emits ZERO even when a matching key exists.
 */
class ResolvesConfigKeyLinkExtractorTest {

    private final ResolvesConfigKeyLinkExtractor extractor = new ResolvesConfigKeyLinkExtractor();

    @Test
    void uniqueKeyFiresExactlyOneLinkWithExactIdsLineAndBand() {
        List<Link> links = extractor.extract(context(List.of(
                javaMethodWithLiteral("com.acme.Dao", "lookup", "C_RESOURCES_READBYID", 88),
                property("C_RESOURCES_READBYID"))));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.sourceId()).isEqualTo("java.method:com.acme.Dao#lookup()");
        assertThat(link.targetId()).isEqualTo("config.property:C_RESOURCES_READBYID");
        assertThat(link.type()).isEqualTo(LexicalLinkTypes.RESOLVES_CONFIG_KEY);
        assertThat(link.id()).isEqualTo("java.method:com.acme.Dao#lookup():"
                + LexicalLinkTypes.RESOLVES_CONFIG_KEY + ":config.property:C_RESOURCES_READBYID");
        assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(link.evidence()).hasSize(1);
        assertThat(link.evidence().get(0).lineStart()).isEqualTo(88);
        assertThat(link.evidence().get(0).lineEnd()).isEqualTo(88);
    }

    @Test
    void evidenceCompletenessAssertsFullShape() {
        List<Link> links = extractor.extract(context(List.of(
                javaMethodWithLiteral("com.acme.Dao", "lookup", "C_RESOURCES_READBYID", 88),
                property("C_RESOURCES_READBYID"))));

        Evidence evidence = links.get(0).evidence().get(0);
        assertThat(evidence.producer()).isEqualTo("lexical-join");
        assertThat(evidence.sourcePath()).isEqualTo("src/Dao.java");
        assertThat(evidence.reason()).contains("C_RESOURCES_READBYID");
        assertThat(evidence.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void ambiguousTwoConfigPropertiesSameKeyEmitsZero() {
        List<Link> links = extractor.extract(context(List.of(
                javaMethodWithLiteral("com.acme.Dao", "lookup", "C_RESOURCES_READBYID", 88),
                property("C_RESOURCES_READBYID"),
                secondPropertyWithSameKey("C_RESOURCES_READBYID"))));

        assertThat(links).isEmpty();
    }

    @Test
    void zeroMatchingConfigPropertyEmitsZero() {
        List<Link> links = extractor.extract(context(List.of(
                javaMethodWithLiteral("com.acme.Dao", "lookup", "C_RESOURCES_READBYID", 88))));

        assertThat(links).isEmpty();
    }

    @Test
    void commonTokenLiteralEmitsZeroEvenWhenAMatchingKeyPropertyExists() {
        List<Link> links = extractor.extract(context(List.of(
                javaMethodWithLiteral("com.acme.Dao", "lookup", "true", 10),
                property("true"))));

        assertThat(links).isEmpty();
    }

    private static Artifact javaMethodWithLiteral(String typeFqn, String methodName, String literal, int line) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("value", literal);
        entry.put("line", line);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("distinctiveStringLiterals", List.of(entry));
        String id = ArtifactIds.javaMethod(typeFqn, methodName, List.of());
        Evidence evidence = new Evidence("java-source", "src/Dao.java", 1, 10, "", "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", methodName, typeFqn + "#" + methodName + "()",
                "Java method", "", "src/Dao.java", fields, "java-source", "artifacts-1", List.of(evidence));
    }

    private static Artifact property(String key) {
        Evidence evidence = new Evidence("properties", "src/db.properties", 7, 7,
                key, "Configuration property declaration", Confidence.EXACT);
        return new Artifact(ArtifactIds.configProperty(key), "config.property", "root", key, key,
                "Configuration property " + key, key, "src/db.properties",
                Map.of("key", key), "properties", "artifacts-1", List.of(evidence));
    }

    private static Artifact secondPropertyWithSameKey(String key) {
        Evidence evidence = new Evidence("properties", "src/other.properties", 3, 3,
                key, "Configuration property declaration", Confidence.EXACT);
        return new Artifact("config.property:other/" + key, "config.property", "root", key, key,
                "Configuration property " + key, key, "src/other.properties",
                Map.of("key", key), "properties", "artifacts-1", List.of(evidence));
    }

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
