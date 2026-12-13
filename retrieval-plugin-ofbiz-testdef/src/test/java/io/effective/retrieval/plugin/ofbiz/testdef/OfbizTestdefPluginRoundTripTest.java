package io.effective.retrieval.plugin.ofbiz.testdef;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 259 lane (b) — the full plugin pipeline: the artifact extractor's testdef source feeds the link
 * extractor (over a project that also has the production java.class), producing a read-model-traversable
 * {@code tests} edge whose source is a {@code test.junit.method} (SC-004 topology) — exercised through both
 * the artifact and link extractors of the SAME plugin instance.
 */
class OfbizTestdefPluginRoundTripTest {

    @TempDir
    Path project;

    @Test
    void artifactSourceFeedsLinkExtractorToProductionClass() throws IOException {
        Files.createDirectories(project.resolve("framework/base/testdef"));
        Files.writeString(project.resolve("framework/base/testdef/basetests.xml"),
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"basetests\">\n"
                        + "  <junit-test-suite class-name=\"org.x.DelegatorUnitTests\"/>\n"
                        + "</test-suite>\n");

        OfbizTestdefRetrievalPlugin plugin = new OfbizTestdefRetrievalPlugin();

        // Phase 1: the plugin's artifact extractor over the project.
        List<Artifact> testdefArtifacts =
                plugin.artifactExtractors().getFirst().extract(project, extractionContext());

        // Combine with the production java.class artifacts the java-source plugin would have produced.
        List<Artifact> all = new ArrayList<>(testdefArtifacts);
        all.add(javaClass("org.x.Delegator"));
        all.add(javaClass("org.x.DelegatorUnitTests"));

        // Phase 2: the plugin's link extractor over the combined artifact set.
        List<Link> links = plugin.linkExtractors().getFirst()
                .extract(new LinkContext(profile(), q -> {
                    throw new AssertionError("lookup not expected");
                }, all, LinkExtractionScope.PROJECT_WIDE));

        assertThat(links).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("tests");
            assertThat(link.sourceId())
                    .isEqualTo("test.junit.method:org.x.DelegatorUnitTests#ofbizTestdefSuite");
            assertThat(link.targetId()).isEqualTo("java.class:org.x.Delegator");
            assertThat(link.confidence()).isEqualTo(Confidence.HEURISTIC);
            assertThat(link.producer()).isEqualTo("ofbiz-testdef");
        });
        // The source artifact really exists in the produced set (no dangling edge).
        assertThat(testdefArtifacts).extracting(Artifact::id)
                .contains("test.junit.method:org.x.DelegatorUnitTests#ofbizTestdefSuite");
    }

    private ExtractionContext extractionContext() {
        return new ExtractionContext(profile(), q -> {
            throw new AssertionError("lookup not expected");
        });
    }

    private ProjectProfile profile() {
        return new ProjectProfile("test", project, List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "test");
    }

    private static Artifact javaClass(String fqn) {
        Evidence evidence = new Evidence("java-source", "Foo.java", 1, 1, simpleName(fqn), "class",
                Confidence.EXACT);
        return new Artifact(ArtifactIds.javaClass(fqn), "java.class", "root", simpleName(fqn), fqn,
                "summary", simpleName(fqn), "Foo.java", Map.of(), "java-source", "artifacts-1",
                List.of(evidence));
    }

    private static String simpleName(String fqn) {
        int boundary = Math.max(fqn.lastIndexOf('.'), fqn.lastIndexOf('$'));
        return boundary < 0 ? fqn : fqn.substring(boundary + 1);
    }
}
