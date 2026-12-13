package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Link;
import org.junit.jupiter.api.Test;

/**
 * T026 (SC-002, FR-009/FR-009a/FR-011/FR-012, research R4) — drive the REAL java-source extractor over
 * src/main/java + the javadoc extractor over apidocs, run the resolver; assert EXACTLY the expected
 * EXACT documents link set, each param-matrix row RESOLVING to its unique java.method, ambiguous +
 * unresolved outcomes, and ZERO dangling EXACT links.
 */
class JavadocDocumentsLinkMatrixTest {

    private JavadocTestSupport.LinkRun run() {
        return JavadocTestSupport.resolveMatrixLinks();
    }

    @Test
    void exactDocumentsLinkIdSet() {
        // The full EXACT documents link set (class + each resolving method row). foo(Inner) is NOT here
        // (ambiguous); OnlyDoc class + orphan are NOT here (unresolved).
        assertThat(run().linkIdsOfType(JavadocLinkResolver.LINK_DOCUMENTS)).containsExactlyInAnyOrder(
                "javadoc.class:org.example.matrix.Api:documents:java.class:org.example.matrix.Api",
                "javadoc.class:org.example.matrix.Other:documents:java.class:org.example.matrix.Other",
                "javadoc.class:org.example.matrix.Other.Inner:documents:java.class:org.example.matrix.Other.Inner",
                "javadoc.class:org.example.matrix.Outer:documents:java.class:org.example.matrix.Outer",
                "javadoc.class:org.example.matrix.Outer.Inner:documents:java.class:org.example.matrix.Outer.Inner",
                "javadoc.class:org.example.matrix.Patient:documents:java.class:org.example.matrix.Patient",
                "javadoc.method:org.example.matrix.Api#describe():documents:java.method:org.example.matrix.Api#describe()",
                "javadoc.method:org.example.matrix.Api#find(String):documents:java.method:org.example.matrix.Api#find(String)",
                "javadoc.method:org.example.matrix.Api#find(int):documents:java.method:org.example.matrix.Api#find(int)",
                "javadoc.method:org.example.matrix.Api#greet(String):documents:java.method:org.example.matrix.Api#greet(String)",
                "javadoc.method:org.example.matrix.Api#handle(Inner):documents:java.method:org.example.matrix.Api#handle(Outer.Inner)",
                "javadoc.method:org.example.matrix.Api#matrix(int[][]):documents:java.method:org.example.matrix.Api#matrix(int[][])",
                "javadoc.method:org.example.matrix.Api#save(List):documents:java.method:org.example.matrix.Api#save(List<Patient>)",
                "javadoc.method:org.example.matrix.Api#sum(int[]):documents:java.method:org.example.matrix.Api#sum(int[])",
                "javadoc.method:org.example.matrix.Api#tag(String[]):documents:java.method:org.example.matrix.Api#tag(String...)",
                "javadoc.method:org.example.matrix.Patient#getName():documents:java.method:org.example.matrix.Patient#getName()");
    }

    @Test
    void eachParamMatrixRowResolvesToItsUniqueJavaMethod() {
        var run = run();
        // imported simple, generic, varargs, single-dim, multi-dim, inner enclosing-path, primitive.
        assertResolves(run, "javadoc.method:org.example.matrix.Api#greet(String)",
                "java.method:org.example.matrix.Api#greet(String)");
        assertResolves(run, "javadoc.method:org.example.matrix.Api#save(List)",
                "java.method:org.example.matrix.Api#save(List<Patient>)");
        assertResolves(run, "javadoc.method:org.example.matrix.Api#tag(String[])",
                "java.method:org.example.matrix.Api#tag(String...)");
        assertResolves(run, "javadoc.method:org.example.matrix.Api#sum(int[])",
                "java.method:org.example.matrix.Api#sum(int[])");
        assertResolves(run, "javadoc.method:org.example.matrix.Api#matrix(int[][])",
                "java.method:org.example.matrix.Api#matrix(int[][])");
        assertResolves(run, "javadoc.method:org.example.matrix.Api#handle(Inner)",
                "java.method:org.example.matrix.Api#handle(Outer.Inner)");
        assertResolves(run, "javadoc.method:org.example.matrix.Api#find(int)",
                "java.method:org.example.matrix.Api#find(int)");
    }

    @Test
    void everyDocumentsLinkIsExactConfidence() {
        run().links().stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS))
                .forEach(l -> assertThat(l.confidence()).isEqualTo(Confidence.EXACT));
    }

    @Test
    void finalSegmentCollisionPairIsAmbiguousNotLinked() {
        var run = run();
        // foo(Outer.Inner) + foo(Other.Inner) both key to foo(Inner) → NO documents link + 1 ambiguous.
        assertThat(run.links())
                .noneMatch(l -> l.sourceId().equals("javadoc.method:org.example.matrix.Api#foo(Inner)")
                        && l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS));
        assertThat(run.diagnosticCount(JavadocDiagnosticCodes.DOCUMENTS_AMBIGUOUS)).isEqualTo(1);
    }

    @Test
    void depOnlyDocAndOrphanAreUnresolvedNotLinked() {
        var run = run();
        // OnlyDoc class + orphan method have no java.* match → 2 documents_unresolved, no link.
        assertThat(run.links())
                .noneMatch(l -> l.sourceId().contains("OnlyDoc")
                        && l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS));
        assertThat(run.diagnosticCount(JavadocDiagnosticCodes.DOCUMENTS_UNRESOLVED)).isEqualTo(2);
    }

    @Test
    void noDanglingExactDocumentsLinks() {
        var run = run();
        var ids = run.artifacts().stream().map(io.effective.retrieval.core.api.model.Artifact::id)
                .collect(java.util.stream.Collectors.toSet());
        run.links().stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS))
                .forEach(l -> {
                    assertThat(ids).contains(l.sourceId());
                    assertThat(ids).contains(l.targetId());
                });
    }

    @Test
    void classResolvesButDocumentedMethodDoesNotMintsClassLinkAndOneMethodUnresolved() {
        // US2-AS3: a javadoc.method whose CONTAINING class resolves (clone() documented on Patient) but
        // whose erased method key has NO java.method candidate → the CLASS documents link IS minted, NO
        // documents link from that method, and DOCUMENTS_UNRESOLVED increments by exactly 1 recorded once
        // against that method id. Driven deterministically (constructed artifacts) to avoid fixture churn.
        io.effective.retrieval.core.api.model.Artifact javaClass = typeArtifact(
                "java.class", "org.example.matrix.Patient");
        io.effective.retrieval.core.api.model.Artifact javadocClass = typeArtifact(
                "javadoc.class", "org.example.matrix.Patient");
        io.effective.retrieval.core.api.model.Artifact javadocMethod = methodArtifact(
                "org.example.matrix.Patient#clone()");

        java.util.List<io.effective.retrieval.core.api.model.Diagnostic> diags = new java.util.ArrayList<>();
        java.util.List<Link> links = new JavadocLinkResolver(50)
                .extract(java.util.List.of(javaClass, javadocClass, javadocMethod), diags::add);

        // CLASS documents link IS present.
        assertThat(links).anyMatch(l -> l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS)
                && l.sourceId().equals("javadoc.class:org.example.matrix.Patient")
                && l.targetId().equals("java.class:org.example.matrix.Patient"));
        // NO documents link from the unresolved method.
        assertThat(links).noneMatch(l -> l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS)
                && l.sourceId().equals("javadoc.method:org.example.matrix.Patient#clone()"));
        // DOCUMENTS_UNRESOLVED recorded exactly once, against the method id.
        var unresolved = diags.stream()
                .filter(d -> d.code().equals(JavadocDiagnosticCodes.DOCUMENTS_UNRESOLVED))
                .filter(d -> "javadoc.method:org.example.matrix.Patient#clone()"
                        .equals(d.details().get("sourceId")))
                .toList();
        assertThat(unresolved).hasSize(1);
    }

    private io.effective.retrieval.core.api.model.Artifact typeArtifact(String kind, String fqn) {
        var e = new io.effective.retrieval.core.api.model.Evidence(
                "x", "x/" + fqn + ".java", 1, 1, "", "r", Confidence.EXACT);
        return new io.effective.retrieval.core.api.model.Artifact(kind + ":" + fqn, kind, "root",
                fqn.substring(fqn.lastIndexOf('.') + 1), fqn, "s", "t", "x/" + fqn,
                java.util.Map.of(), kind.startsWith("javadoc") ? "javadoc" : "java", "g",
                java.util.List.of(e));
    }

    private io.effective.retrieval.core.api.model.Artifact methodArtifact(String qualifiedName) {
        var e = new io.effective.retrieval.core.api.model.Evidence(
                "javadoc", "apidocs/Patient.html", 5, 5, "", "r", Confidence.EXACT);
        String name = qualifiedName.substring(qualifiedName.indexOf('#') + 1, qualifiedName.indexOf('('));
        return new io.effective.retrieval.core.api.model.Artifact(
                "javadoc.method:" + qualifiedName, "javadoc.method", "root", name, qualifiedName, "s", "t",
                "apidocs/Patient.html", java.util.Map.of(), "javadoc", "g", java.util.List.of(e));
    }

    private void assertResolves(JavadocTestSupport.LinkRun run, String sourceId, String targetId) {
        Link link = run.links().stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_DOCUMENTS))
                .filter(l -> l.sourceId().equals(sourceId))
                .findFirst().orElseThrow(() -> new AssertionError("no documents link from " + sourceId));
        assertThat(link.targetId()).isEqualTo(targetId);
        assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
    }
}
