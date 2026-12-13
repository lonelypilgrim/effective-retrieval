package io.effective.retrieval.core.runtime.impact.diff;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.impact.diff.ArtifactSpanIndex.Span;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 531 (T009, plan D6): spans come from the served location rule; an artifact without lines has none. */
class ArtifactSpanIndexTest {

    @Test
    void spansComeFromPrimaryEvidenceShortestFirstThenById() {
        ArtifactSpanIndex index = ArtifactSpanIndex.build(DiffTestGraphs.snapshot(List.of(
                DiffTestGraphs.withEvidence("java.class:p.T", "java.class", "src/p/T.java", 3, 20),
                DiffTestGraphs.withEvidence("java.method:p.T#b()", "java.method", "src/p/T.java", 10, 12),
                DiffTestGraphs.withEvidence("java.method:p.T#a()", "java.method", "src/p/T.java", 6, 8),
                DiffTestGraphs.withEvidence("java.field:p.T#f", "java.field", "src/p/T.java", 5, 5)),
                List.of()));

        assertThat(index.forPath("src/p/T.java")).containsExactly(
                new Span("java.field:p.T#f", 5, 5),
                new Span("java.method:p.T#a()", 6, 8),
                new Span("java.method:p.T#b()", 10, 12),
                new Span("java.class:p.T", 3, 20));
    }

    @Test
    void anArtifactWithoutLinesIsNeverASpan() {
        ArtifactSpanIndex index = ArtifactSpanIndex.build(DiffTestGraphs.snapshot(List.of(
                DiffTestGraphs.withoutLines("java.package:p", "java.package", "src/p/T.java"),
                DiffTestGraphs.withoutLines("x.none:n", "x.none", null)), List.of()));

        assertThat(index.forPath("src/p/T.java")).isEmpty();
    }

    @Test
    void anUnknownPathHasNoSpans() {
        ArtifactSpanIndex index = ArtifactSpanIndex.build(DiffTestGraphs.snapshot(List.of(), List.of()));

        assertThat(index.forPath("src/Nope.java")).isEmpty();
    }
}
