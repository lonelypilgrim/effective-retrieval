package io.effective.retrieval.plugin.annotationentrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (D5/FR-007; post-impl H1) — the entrypoint→java.method bridge that the single-hop handler
 * chain walks to reach the underlying method: a link is minted ONLY when the matching {@code java.method}
 * is indexed (no dangling link), using the plugin-owned namespaced {@code entrypoint.annotated.handled_by}
 * link type (NOT the shared {@code calls} edge, which would pollute reverse-calls consumers).
 */
class AnnotationEntrypointMethodLinkExtractorTest {

    private final AnnotationEntrypointMethodLinkExtractor extractor =
            new AnnotationEntrypointMethodLinkExtractor();

    private static Artifact art(String id, String kind) {
        Evidence e = new Evidence("p", "src/X.java", 5, 5, "", "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "root", "n", "n", "summary", "search", "src/X.java:L5", Map.of(),
                "p", "g", List.of(e));
    }

    @Test
    void bridgesEntrypointToMatchingJavaMethodViaHandledBy() {
        List<Link> links = extractor.extract(List.of(
                art("entrypoint.annotated:com.x.R#read()", "entrypoint.annotated"),
                art("java.method:com.x.R#read()", "java.method")));

        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.sourceId()).isEqualTo("entrypoint.annotated:com.x.R#read()");
            assertThat(l.targetId()).isEqualTo("java.method:com.x.R#read()");
            // Post-impl H1: the dedicated namespaced bridge link type, NOT the shared 'calls' edge.
            assertThat(l.type()).isEqualTo("entrypoint.annotated.handled_by");
        });
    }

    @Test
    void mintsNoLinkWhenMatchingJavaMethodIsAbsent() {
        List<Link> links = extractor.extract(List.of(
                art("entrypoint.annotated:com.x.R#read()", "entrypoint.annotated")));
        assertThat(links).isEmpty();
    }
}
