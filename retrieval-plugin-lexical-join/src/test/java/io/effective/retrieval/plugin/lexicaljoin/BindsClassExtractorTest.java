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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 287 (AC-005/AC-006/AC-016/AC-021, FR-007/FR-008/FR-009) — {@code config.property} -&gt;
 * {@code java.class} join. Unique FQN fires exactly one link; ambiguous (2+) or zero matches emit ZERO;
 * {@code value=default} (common token), an inner-class FQN, and a redacted value all emit ZERO.
 */
class BindsClassExtractorTest {

    private final BindsClassLinkExtractor extractor = new BindsClassLinkExtractor();

    @Test
    void uniqueFqnFiresExactlyOneLink() {
        List<Link> links = extractor.extract(context(List.of(
                property("db.vfs.driver", "org.opencms.db.mysql.CmsStorageVfsDriver"),
                javaClass("org.opencms.db.mysql.CmsStorageVfsDriver"))));

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.sourceId()).isEqualTo("config.property:db.vfs.driver");
        assertThat(link.targetId()).isEqualTo("java.class:org.opencms.db.mysql.CmsStorageVfsDriver");
        assertThat(link.type()).isEqualTo(LexicalLinkTypes.BINDS_CLASS);
        assertThat(link.id()).isEqualTo("config.property:db.vfs.driver:" + LexicalLinkTypes.BINDS_CLASS
                + ":java.class:org.opencms.db.mysql.CmsStorageVfsDriver");
        assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void evidenceCompletenessAssertsFullShape() {
        List<Link> links = extractor.extract(context(List.of(
                property("db.vfs.driver", "org.opencms.db.mysql.CmsStorageVfsDriver"),
                javaClass("org.opencms.db.mysql.CmsStorageVfsDriver"))));

        Evidence evidence = links.get(0).evidence().get(0);
        assertThat(evidence.producer()).isEqualTo("lexical-join");
        assertThat(evidence.sourcePath()).isEqualTo("src/db.properties");
        assertThat(evidence.reason()).contains("org.opencms.db.mysql.CmsStorageVfsDriver");
        assertThat(evidence.confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void ambiguousTwoClassesSameFqnEmitsZero() {
        List<Link> links = extractor.extract(context(List.of(
                property("db.vfs.driver", "org.opencms.db.mysql.CmsStorageVfsDriver"),
                javaClass("org.opencms.db.mysql.CmsStorageVfsDriver"),
                secondJavaClassWithSameFqn("org.opencms.db.mysql.CmsStorageVfsDriver"))));

        assertThat(links).isEmpty();
    }

    @Test
    void noMatchingClassEmitsZero() {
        List<Link> links = extractor.extract(context(List.of(
                property("db.vfs.driver", "org.opencms.db.mysql.CmsStorageVfsDriver"))));

        assertThat(links).isEmpty();
    }

    @Test
    void valueDefaultEmitsZero() {
        List<Link> links = extractor.extract(context(List.of(
                property("some.driver", "default"),
                javaClass("org.opencms.db.mysql.CmsStorageVfsDriver"))));

        assertThat(links).isEmpty();
    }

    @Test
    void innerClassFqnValueEmitsZeroEvenWhenThatExactClassExists() {
        List<Link> links = extractor.extract(context(List.of(
                property("some.driver", "com.example.Outer$Inner"),
                javaClass("com.example.Outer$Inner"))));

        assertThat(links).isEmpty();
    }

    @Test
    void redactedValueEmitsZero() {
        // Redaction-safety control (FR-007/FR-018): a [REDACTED] value (e.g. a password key redacted
        // upstream by 282/G1) must never pass the FQN gate.
        List<Link> links = extractor.extract(context(List.of(
                property("db.password", "[REDACTED]"),
                javaClass("org.opencms.db.mysql.CmsStorageVfsDriver"))));

        assertThat(links).isEmpty();
    }

    private static Artifact property(String key, String value) {
        Evidence evidence = new Evidence("properties", "src/db.properties", 7, 7,
                key, "Configuration property declaration", Confidence.EXACT);
        Map<String, Object> fields = Map.of("key", key, "value", value);
        return new Artifact(ArtifactIds.configProperty(key), "config.property", "root", key, key,
                "Configuration property " + key, key, "src/db.properties",
                fields, "properties", "artifacts-1", List.of(evidence));
    }

    private static Artifact javaClass(String fqn) {
        String simpleName = fqn.substring(fqn.lastIndexOf('.') + 1);
        Evidence evidence = new Evidence("java-source", "src/Driver.java", 1, 1, "", "x", Confidence.EXACT);
        return new Artifact(ArtifactIds.javaClass(fqn), "java.class", "root", simpleName, fqn,
                "Java class " + fqn, fqn, "src/Driver.java", Map.of(), "java-source", "artifacts-1",
                List.of(evidence));
    }

    private static Artifact secondJavaClassWithSameFqn(String fqn) {
        String simpleName = fqn.substring(fqn.lastIndexOf('.') + 1);
        Evidence evidence = new Evidence("java-source", "src/other/Driver.java", 1, 1, "", "x",
                Confidence.EXACT);
        return new Artifact("java.class:other/" + fqn, "java.class", "root", simpleName, fqn,
                "Java class " + fqn, fqn, "src/other/Driver.java", Map.of(), "java-source", "artifacts-1",
                List.of(evidence));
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
