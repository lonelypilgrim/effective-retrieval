package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * T037 (SC-009, FR-024, research R9) — re-index the matrix twice with RANDOMIZED artifact/link arrival
 * order; assert byte-identical javadoc.* artifact ids, link ids, field maps, ordering, searchableText,
 * and identical artifact/link/diagnostic SETS across both runs.
 */
class JavadocDeterminismTest {

    @Test
    void twoExtractionRunsProduceByteIdenticalArtifacts() {
        JavadocTestSupport.Extraction run1 = JavadocTestSupport.extractMatrix();
        JavadocTestSupport.Extraction run2 = JavadocTestSupport.extractMatrix();

        assertThat(run1.artifactIds()).isEqualTo(run2.artifactIds());
        for (Artifact a : run1.artifacts()) {
            Artifact b = run2.byId(a.id());
            assertThat(b.searchableText()).as("searchableText of " + a.id())
                    .isEqualTo(a.searchableText());
            assertThat(b.fields()).as("fields of " + a.id()).isEqualTo(a.fields());
            assertThat(b.summary()).isEqualTo(a.summary());
            assertThat(b.evidence().get(0).lineStart()).isEqualTo(a.evidence().get(0).lineStart());
        }
        assertThat(codes(run1.diagnostics())).isEqualTo(codes(run2.diagnostics()));
    }

    @Test
    void linkResolutionIsOrderIndependent() {
        List<Artifact> base = JavadocTestSupport.matrixArtifactsWithJavaSource();

        List<Link> links1 = resolve(base, 1L);
        List<Link> links2 = resolve(base, 999L);

        assertThat(linkIds(links1)).isEqualTo(linkIds(links2));
        // Link ids are sorted → byte-identical ordered list regardless of input order.
        for (int i = 0; i < links1.size(); i++) {
            assertThat(links1.get(i).id()).isEqualTo(links2.get(i).id());
            assertThat(links1.get(i).targetId()).isEqualTo(links2.get(i).targetId());
        }
    }

    private List<Link> resolve(List<Artifact> base, long seed) {
        List<Artifact> shuffled = new ArrayList<>(base);
        Collections.shuffle(shuffled, new Random(seed));
        List<Diagnostic> diags = new ArrayList<>();
        return new JavadocLinkResolver(JavadocRetrievalPlugin.DEFAULT_REFERENCE_CAP)
                .extract(shuffled, diags::add);
    }

    private static List<String> linkIds(List<Link> links) {
        return links.stream().map(Link::id).toList();
    }

    private static List<String> codes(List<Diagnostic> diags) {
        return diags.stream().map(Diagnostic::code).sorted().toList();
    }
}
