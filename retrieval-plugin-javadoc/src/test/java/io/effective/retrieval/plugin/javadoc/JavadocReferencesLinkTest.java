package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * T028 (SC-003, FR-013..016) — INFERRED javadoc.references: resolved-only, unresolved →
 * reference_unresolved, over-cap → references_truncated, no self-loop, de-dup, external ignored.
 */
class JavadocReferencesLinkTest {

    private Artifact javadocClass(String fqn, List<String> referenceFqns) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("docKind", "javadoc");
        fields.put(JavadocArtifactFactory.REFERENCE_FQNS, referenceFqns);
        Evidence e = new Evidence("javadoc", "apidocs/" + fqn + ".html", 5, 5, "", "r", Confidence.EXACT);
        return new Artifact("javadoc.class:" + fqn, "javadoc.class", "root", "n", fqn, "s", "t",
                "apidocs/" + fqn + ".html", fields, "javadoc", "g", List.of(e));
    }

    private Artifact javaClass(String fqn) {
        Evidence e = new Evidence("java", "src/" + fqn + ".java", 1, 1, "", "r", Confidence.EXACT);
        return new Artifact("java.class:" + fqn, "java.class", "root", "n", fqn, "s", "t",
                "src/" + fqn + ".java", new LinkedHashMap<>(), "java", "g", List.of(e));
    }

    private List<Link> resolve(List<Artifact> artifacts, List<Diagnostic> diags, int cap) {
        return new JavadocLinkResolver(cap).extract(artifacts, diags::add);
    }

    @Test
    void referenceResolvesToJavaClassWhenNoJavadocClassTarget() {
        // The fallback branch: p.B exists ONLY as a java.class (no javadoc.class:p.B). The reference must
        // resolve to the java.class id with exactly one INFERRED link and the exact link id.
        Artifact a = javadocClass("p.A", List.of("p.B"));
        Artifact javaB = javaClass("p.B");
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(List.of(a, javaB), diags, 50).stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES)).toList();

        assertThat(links).hasSize(1);
        Link ref = links.get(0);
        assertThat(ref.sourceId()).isEqualTo("javadoc.class:p.A");
        assertThat(ref.targetId()).isEqualTo("java.class:p.B");
        assertThat(ref.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(ref.id()).isEqualTo("javadoc.class:p.A:javadoc.references:java.class:p.B");
    }

    @Test
    void resolvedReferenceMintsExactlyOneInferredLink() {
        Artifact a = javadocClass("p.A", List.of("p.B"));
        Artifact b = javadocClass("p.B", List.of());
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(List.of(a, b), diags, 50).stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES)).toList();

        assertThat(links).hasSize(1);
        Link ref = links.get(0);
        assertThat(ref.sourceId()).isEqualTo("javadoc.class:p.A");
        assertThat(ref.targetId()).isEqualTo("javadoc.class:p.B");
        assertThat(ref.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(ref.id()).isEqualTo("javadoc.class:p.A:javadoc.references:javadoc.class:p.B");
    }

    @Test
    void absentTargetEmitsExactlyOneReferenceUnresolvedNoLink() {
        Artifact a = javadocClass("p.A", List.of("p.Missing"));
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(List.of(a), diags, 50).stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES)).toList();

        assertThat(links).isEmpty();
        assertThat(diags.stream().filter(d -> d.code().equals(JavadocDiagnosticCodes.REFERENCE_UNRESOLVED)))
                .hasSize(1);
    }

    @Test
    void overCapTruncatesWithExactlyOneTruncatedDiagnosticAndDeterministicRetainedSet() {
        List<String> targets = new ArrayList<>();
        List<Artifact> all = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String fqn = "p.T" + i;
            targets.add(fqn);
            all.add(javadocClass(fqn, List.of()));
        }
        Artifact source = javadocClass("p.A", targets);
        all.add(source);

        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(all, diags, 3).stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES)
                        && l.sourceId().equals("javadoc.class:p.A")).toList();

        assertThat(links).hasSize(3);
        // Deterministic retained set: the first 3 in insertion order.
        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "javadoc.class:p.T0", "javadoc.class:p.T1", "javadoc.class:p.T2");
        assertThat(diags.stream().filter(d -> d.code().equals(JavadocDiagnosticCodes.REFERENCES_TRUNCATED)))
                .hasSize(1);
        assertThat(diags.stream().filter(d -> d.code().equals(JavadocDiagnosticCodes.REFERENCES_TRUNCATED))
                .findFirst().orElseThrow().details().get("overflow")).isEqualTo(2);
    }

    @Test
    void selfReferenceMintsNoSelfLoop() {
        // A references its OWN type FQN → filtered, no self-loop.
        Artifact a = javadocClass("p.A", List.of("p.A"));
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(List.of(a), diags, 50).stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES)).toList();
        assertThat(links).isEmpty();
    }

    @Test
    void duplicateReferencesAreDeduplicated() {
        Artifact a = javadocClass("p.A", List.of("p.B", "p.B", "p.B"));
        Artifact b = javadocClass("p.B", List.of());
        List<Diagnostic> diags = new ArrayList<>();
        List<Link> links = resolve(List.of(a, b), diags, 50).stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES)).toList();
        assertThat(links).hasSize(1);
    }

    @Test
    void matrixDescribeReferencesPatientAndOuterButNotExternalString() {
        // The real fixture: describe()/@see captures same-root Patient + Outer; java.lang.String is
        // external (class=external-link) and is NOT captured.
        var run = JavadocTestSupport.resolveMatrixLinks();
        List<Link> refs = run.links().stream()
                .filter(l -> l.type().equals(JavadocLinkResolver.LINK_REFERENCES))
                .filter(l -> l.sourceId().equals("javadoc.method:org.example.matrix.Api#describe()"))
                .toList();
        // The full known same-root reference set for describe(): Patient (return type + body) + Outer
        // (@see). java.lang.String is external (class=external-link) and is NOT captured.
        assertThat(refs).extracting(Link::targetId).containsExactlyInAnyOrder(
                "javadoc.class:org.example.matrix.Patient",
                "javadoc.class:org.example.matrix.Outer");
        assertThat(refs).extracting(Link::targetId)
                .noneMatch(id -> id.toLowerCase(java.util.Locale.ROOT).contains("string"));
    }
}
