package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T015 (SC-007, FR-003) — distinct-erased overloads yield distinct ids with no collision; the
 * final-segment-collision overload pair collapses to a single surviving id + a duplicate_section WARN
 * (the ambiguity is a LINK-side outcome, Phase 2).
 */
class JavadocOverloadTest {

    @Test
    void distinctErasedOverloadsAreDistinctIds() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        assertThat(ex.idsOfKind(JavadocArtifactFactory.KIND_METHOD))
                .contains(
                        "javadoc.method:org.example.matrix.Api#find(int)",
                        "javadoc.method:org.example.matrix.Api#find(String)");
    }

    @Test
    void finalSegmentCollisionOverloadsCollapseToOneSurvivingIdAsParsed() {
        JavadocTestSupport.Extraction ex = JavadocTestSupport.extractMatrix();
        long fooCount = ex.idsOfKind(JavadocArtifactFactory.KIND_METHOD).stream()
                .filter(id -> id.equals("javadoc.method:org.example.matrix.Api#foo(Inner)"))
                .count();
        assertThat(fooCount).isEqualTo(1);
        // First-wins de-dup emits EXACTLY ONE javadoc.duplicate_section for the collapsed second anchor.
        assertThat(ex.diagnosticCount(JavadocDiagnosticCodes.DUPLICATE_SECTION)).isEqualTo(1);
    }
}
