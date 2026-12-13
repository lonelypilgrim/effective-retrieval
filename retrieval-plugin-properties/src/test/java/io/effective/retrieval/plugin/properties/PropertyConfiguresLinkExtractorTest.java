package io.effective.retrieval.plugin.properties;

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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 067 — the conservative {@code configures} link: leading key segment → existing target,
 * bean preferred over class on collision, never a speculative link to a non-existent target.
 */
class PropertyConfiguresLinkExtractorTest {

    @Test
    void linksPropertyToBeanByLeadingSegmentPreferringBeanOverClass() {
        List<Link> links = new PropertyConfiguresLinkExtractor().extract(context(List.of(
                property("dataSource.url"),
                artifact("spring.bean:dataSource", "spring.bean", "dataSource"),
                artifact("java.class:com.acme.DataSource", "java.class", "DataSource"))));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("configures");
            assertThat(link.sourceId()).isEqualTo("config.property:dataSource.url");
            assertThat(link.targetId()).isEqualTo("spring.bean:dataSource"); // bean preferred over class
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.producer()).isEqualTo("properties");
            assertThat(link.evidence()).isNotEmpty();
        });
    }

    @Test
    void linksToClassWhenNoBeanMatches() {
        List<Link> links = new PropertyConfiguresLinkExtractor().extract(context(List.of(
                property("dataSource.url"),
                artifact("java.class:com.acme.DataSource", "java.class", "DataSource"))));

        assertThat(links).singleElement().satisfies(link ->
                assertThat(link.targetId()).isEqualTo("java.class:com.acme.DataSource"));
    }

    @Test
    void emitsNoLinkWhenNoTargetMatches() {
        assertThat(new PropertyConfiguresLinkExtractor().extract(context(List.of(
                property("mail.host"),
                artifact("spring.bean:dataSource", "spring.bean", "dataSource"))))).isEmpty();
    }

    @Test
    void emitsNoLinkWhenTargetIsAmbiguousWithinAKindAndNoLowerKindMatches() {
        // Two beans named dataSource → ambiguous within spring.bean, and no java.class match → no link.
        assertThat(new PropertyConfiguresLinkExtractor().extract(context(List.of(
                property("dataSource.url"),
                artifact("spring.bean:a/dataSource", "spring.bean", "dataSource"),
                artifact("spring.bean:b/dataSource", "spring.bean", "dataSource"))))).isEmpty();
    }

    @Test
    void bareKeyWithNoSeparatorMatchesWholeKey() {
        assertThat(new PropertyConfiguresLinkExtractor().extract(context(List.of(
                property("dataSource"),
                artifact("spring.bean:dataSource", "spring.bean", "dataSource")))))
                .singleElement().satisfies(link ->
                        assertThat(link.targetId()).isEqualTo("spring.bean:dataSource"));
    }

    private static Artifact property(String key) {
        Evidence evidence = new Evidence("properties", "src/main/resources/app.properties", 7, 7,
                key, "Configuration property declaration", Confidence.EXACT);
        return new Artifact(ArtifactIds.configProperty(key), "config.property", "root", key, key,
                "Configuration property " + key, key, "src/main/resources/app.properties",
                Map.of("key", key), "properties", "artifacts-1", List.of(evidence));
    }

    private static Artifact artifact(String id, String kind, String name) {
        Evidence evidence = new Evidence("p", "X.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, name, "summary", name, "X.java",
                Map.of(), "p", "artifacts-1", List.of(evidence));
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
