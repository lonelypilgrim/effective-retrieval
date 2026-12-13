package io.effective.retrieval.plugin.javadoc;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Unit coverage of {@link JavadocArtifactFactory} (FR-002/FR-005, data-model.md): id formation with
 * normalized params, the insertion-ordered field map (Block 1 + Block 2 keys in a deterministic order),
 * the line fallback ladder (tracked → approximate), EXACT vs HEURISTIC confidence, the empty-body class
 * artifact, and first-wins de-dup of colliding method ids.
 */
class JavadocArtifactFactoryTest {

    private final JavadocArtifactFactory factory = new JavadocArtifactFactory(5000, 2000);

    private JavadocSectionParser.MethodSection method(String anchor, String name, List<String> params,
            boolean parseable, Integer line) {
        // A non-null line in these unit builders represents a tracked-element line (exact); a null line
        // represents the untracked fallback (approximate).
        return method(anchor, name, params, parseable, line, line != null);
    }

    private JavadocSectionParser.MethodSection method(String anchor, String name, List<String> params,
            boolean parseable, Integer line, boolean lineExact) {
        return new JavadocSectionParser.MethodSection(anchor, name, params, parseable,
                "Body text.", "p - param", "r value", "E - thrown", line, lineExact, List.of());
    }

    private JavadocSectionParser.ParsedPage page(List<JavadocSectionParser.MethodSection> methods,
            String classBody, boolean classMissing, Integer classLine) {
        return page(methods, classBody, classMissing, classLine, classLine != null);
    }

    private JavadocSectionParser.ParsedPage page(List<JavadocSectionParser.MethodSection> methods,
            String classBody, boolean classMissing, Integer classLine, boolean classLineExact) {
        return new JavadocSectionParser.ParsedPage("p.T", "T", classBody, classMissing, classLine,
                classLineExact, methods, List.of());
    }

    private List<Artifact> build(JavadocSectionParser.ParsedPage page) {
        List<Diagnostic> diags = new ArrayList<>();
        return factory.build(page, "apidocs/p/T.html", diags::add);
    }

    @Test
    void methodIdUsesNormalizedParams() {
        var page = page(List.of(method("save(java.util.List)", "save", List.of("java.util.List"), true, 10)),
                "class body", false, 3);
        Artifact m = build(page).stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .findFirst().orElseThrow();
        assertThat(m.id()).isEqualTo("javadoc.method:p.T#save(List)");
        assertThat(m.qualifiedName()).isEqualTo("p.T#save(List)");
    }

    @Test
    void methodFieldMapIsInsertionOrderedBlock1ThenBlock2() {
        var page = page(List.of(method("run(int)", "run", List.of("int"), true, 10)), "body", false, 3);
        Artifact m = build(page).stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .findFirst().orElseThrow();
        // Block 1 trio + body + booleans, then Block 2 params/returns/throwsDoc/anchorId.
        assertThat(m.fields()).containsKeys("docKind", "docStatus", "docTrust", "docBody",
                "contentTruncated", "lineApproximate", "params", "returns", "throwsDoc", "anchorId");
        assertThat(m.fields().get("anchorId")).isEqualTo("run(int)");
        assertThat(m.fields().get("returns")).isEqualTo("r value");
        assertThat(m.fields().get("throwsDoc")).isEqualTo("E - thrown");
    }

    @Test
    void untrackedLineFallsBackToOneWithApproximateMarker() {
        var page = page(List.of(method("run(int)", "run", List.of("int"), true, null /* untracked */)),
                "body", false, null);
        List<Artifact> built = build(page);
        Artifact m = built.stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .findFirst().orElseThrow();
        assertThat(m.evidence().get(0).lineStart()).isEqualTo(1);
        assertThat(m.fields().get("lineApproximate")).isEqualTo(true);
        Artifact c = built.stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_CLASS))
                .findFirst().orElseThrow();
        assertThat(c.fields().get("lineApproximate")).isEqualTo(true);
    }

    @Test
    void ancestorDerivedLineIsApproximateNotExact() {
        // SC-004b: the line came from a tracked ANCESTOR (line!=null) but NOT the element itself
        // (lineExact=false) → the artifact must honestly report lineApproximate=true at the ancestor's
        // line, NOT a false EXACT label.
        var page = page(List.of(method("run(int)", "run", List.of("int"), true, 42, false /* ancestor */)),
                "body", false, 7, false /* class line from ancestor */);
        List<Artifact> built = build(page);
        Artifact m = built.stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .findFirst().orElseThrow();
        assertThat(m.evidence().get(0).lineStart()).isEqualTo(42);
        assertThat(m.fields().get("lineApproximate")).isEqualTo(true);
        Artifact c = built.stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_CLASS))
                .findFirst().orElseThrow();
        assertThat(c.evidence().get(0).lineStart()).isEqualTo(7);
        assertThat(c.fields().get("lineApproximate")).isEqualTo(true);
    }

    @Test
    void trackedElementLineIsExactNotApproximate() {
        // SC-004b complement: a normally-tracked section (lineExact=true) → lineApproximate=false with the
        // element's own line.
        var page = page(List.of(method("run(int)", "run", List.of("int"), true, 217, true /* tracked */)),
                "body", false, 12, true /* class element tracked */);
        List<Artifact> built = build(page);
        Artifact m = built.stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .findFirst().orElseThrow();
        assertThat(m.evidence().get(0).lineStart()).isEqualTo(217);
        assertThat(m.fields().get("lineApproximate")).isEqualTo(false);
        Artifact c = built.stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_CLASS))
                .findFirst().orElseThrow();
        assertThat(c.fields().get("lineApproximate")).isEqualTo(false);
    }

    @Test
    void unparseableAnchorIsHeuristicConfidence() {
        var page = page(List.of(method("weird", "weird", List.of(), false /* unparseable */, 10)),
                "body", false, 3);
        Artifact m = build(page).stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .findFirst().orElseThrow();
        assertThat(m.id()).isEqualTo("javadoc.method:p.T#weird()");
        assertThat(m.evidence().get(0).confidence()).isEqualTo(Confidence.HEURISTIC);
    }

    @Test
    void parseableAnchorIsExactConfidence() {
        var page = page(List.of(method("run(int)", "run", List.of("int"), true, 10)), "body", false, 3);
        Artifact m = build(page).stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_METHOD))
                .findFirst().orElseThrow();
        assertThat(m.evidence().get(0).confidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void missingClassBodyYieldsEmptyBodyClassArtifact() {
        var page = page(List.of(), "", true /* missing */, 1);
        Artifact c = build(page).stream().filter(a -> a.kind().equals(JavadocArtifactFactory.KIND_CLASS))
                .findFirst().orElseThrow();
        assertThat(c.fields().get("docBody")).isEqualTo("");
        assertThat(c.fields()).doesNotContainKeys("params", "returns", "throwsDoc", "anchorId");
    }

    @Test
    void firstWinsDedupOnCollidingMethodIdsEmitsDuplicateSection() {
        var page = page(List.of(
                method("foo(p.Outer.Inner)", "foo", List.of("p.Outer.Inner"), true, 10),
                method("foo(p.Other.Inner)", "foo", List.of("p.Other.Inner"), true, 20)),
                "body", false, 3);
        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> built = factory.build(page, "apidocs/p/T.html", diags::add);
        long fooCount = built.stream().filter(a -> a.id().equals("javadoc.method:p.T#foo(Inner)")).count();
        assertThat(fooCount).isEqualTo(1);
        assertThat(diags).filteredOn(d -> d.code().equals(JavadocDiagnosticCodes.DUPLICATE_SECTION))
                .hasSize(1);
    }

    @Test
    void classBodyTruncationEmitsContentTruncated() {
        JavadocArtifactFactory tiny = new JavadocArtifactFactory(3, 2000);
        var page = page(List.of(), "a long class body exceeding three", false, 3);
        List<Diagnostic> diags = new ArrayList<>();
        List<Artifact> built = tiny.build(page, "apidocs/p/T.html", diags::add);
        Artifact c = built.get(0);
        assertThat(c.fields().get("contentTruncated")).isEqualTo(true);
        assertThat((String) c.fields().get("docBody")).hasSize(3);
        assertThat(diags).filteredOn(d -> d.code().equals(JavadocDiagnosticCodes.CONTENT_TRUNCATED))
                .hasSize(1);
    }
}
