package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T027 (SC-002a, FR-002/FR-009/FR-013) — a nested type resolves both for documents AND references. The
 * real JDK-25 anchors already render dotted (Outer.Inner); the $→. normalization is asserted
 * directly on the index/normalizer so a binary-name anchor (Outer$Inner) also resolves.
 */
class JavadocNestedTypeResolutionTest {

    @Test
    void nestedTypeDocumentsLinkResolvesToDottedJavaClass() {
        var run = JavadocTestSupport.resolveMatrixLinks();
        assertThat(run.links()).anyMatch(l ->
                l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS)
                        && l.sourceId().equals("javadoc.class:org.example.matrix.Outer.Inner")
                        && l.targetId().equals("java.class:org.example.matrix.Outer.Inner"));
    }

    @Test
    void dollarFormDocumentsTargetNormalizesToDotted() {
        // typeByFqn applies $→.; a javadoc.class id built from a binary-name page still resolves.
        var index = JavadocJavaMethodIndex.from(JavadocTestSupport.matrixArtifactsWithJavaSource());
        assertThat(index.typeByFqn("org.example.matrix.Outer$Inner"))
                .map(io.effective.retrieval.core.api.model.Artifact::id)
                .contains("java.class:org.example.matrix.Outer.Inner");
    }

    @Test
    void dollarFormReferenceTargetNormalizesToDotted() {
        // The same $→. normalization on a references target FQN resolves to the dotted class.
        String resolved = JavadocSectionParser.resolveReferenceFqn(
                "Outer.Inner.html", "org.example.matrix.Api");
        assertThat(resolved).isEqualTo("org.example.matrix.Outer.Inner");
        var index = JavadocJavaMethodIndex.from(JavadocTestSupport.matrixArtifactsWithJavaSource());
        assertThat(index.typeByFqn("org.example.matrix.Outer$Inner"))
                .map(io.effective.retrieval.core.api.model.Artifact::id)
                .contains("java.class:org.example.matrix.Outer.Inner");
    }

    @Test
    void dollarFormReferenceTargetMintsJavadocReferencesLinkToDottedClass() {
        // SC-002a end-to-end: a references target carrying the BINARY name (Outer$Inner) mints an actual
        // javadoc.references LINK to the dotted ...Outer.Inner class (the $→. normalization on the link
        // side, not just the helper).
        var e = new io.effective.retrieval.core.api.model.Evidence(
                "javadoc", "apidocs/org/example/matrix/Source.html", 1, 1, "", "r",
                io.effective.retrieval.core.api.model.Confidence.EXACT);
        var fields = new java.util.LinkedHashMap<String, Object>();
        fields.put(JavadocArtifactFactory.REFERENCE_FQNS,
                java.util.List.of("org.example.matrix.Outer$Inner"));
        var source = new io.effective.retrieval.core.api.model.Artifact(
                "javadoc.class:org.example.matrix.Source", "javadoc.class", "root", "Source",
                "org.example.matrix.Source", "s", "t", "apidocs/org/example/matrix/Source.html",
                fields, "javadoc", "g", java.util.List.of(e));

        java.util.List<io.effective.retrieval.core.api.model.Artifact> artifacts =
                new java.util.ArrayList<>(JavadocTestSupport.matrixArtifactsWithJavaSource());
        artifacts.add(source);
        java.util.List<io.effective.retrieval.core.api.model.Diagnostic> diags = new java.util.ArrayList<>();
        var links = new JavadocLinkResolver(50).extract(artifacts, diags::add);

        assertThat(links).anyMatch(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES)
                && l.sourceId().equals("javadoc.class:org.example.matrix.Source")
                && l.targetId().equals("java.class:org.example.matrix.Outer.Inner")
                && l.confidence() == io.effective.retrieval.core.api.model.Confidence.INFERRED);
    }
}
