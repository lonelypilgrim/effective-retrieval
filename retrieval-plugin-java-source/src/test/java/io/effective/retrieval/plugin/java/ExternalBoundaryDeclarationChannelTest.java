package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 - the declaration channel: an {@code extends} / {@code implements} clause naming a type
 * this repository does not declare.
 *
 * <p>Both green-path {@code extends} shapes are covered, not only {@code implements}. The edge type
 * is fixed by the clause and by nothing else, so an implements-only suite cannot catch a
 * clause-to-edge-type bug - and the spec's only other {@code extends} case is a refusal
 * ({@code extends java.io.IOException}), which does not exercise the mint at all.
 */
class ExternalBoundaryDeclarationChannelTest {

    @TempDir
    Path projectRoot;

    private record Run(List<Artifact> artifacts, List<Link> links, LinkContext context) {
    }

    /**
     * The union as PRODUCTION assembles it: the extractor's artifacts plus the boundary records, run
     * through the platform's placeholder-shadowing rule. Applying that rule here is not decoration —
     * the producer mints a record for every qualifying name without asking what is in the project,
     * and the union filter is where a name this repository DOES declare is removed. A helper that
     * skipped it would be testing a graph the indexer never builds.
     */
    /**
     * The union as the LINK EXTRACTORS see it in production: boundary records appended and the
     * platform's shadowing rule NOT yet applied.
     *
     * <p>The coordinator runs link extraction first and the shadowing rule afterwards, so an
     * extractor is genuinely handed placeholders that will be dropped. That is why both extractors
     * gate their own edges on the same predicate — and why a harness that filters first cannot test
     * the gate. The final Opus review found exactly that: deleting the gate from both extractors
     * left all 767 plugin tests and all 22 integration tests green, because every harness applied
     * the filter before building the context.
     */
    private List<Artifact> unionAsLinkExtractionSeesIt() {
        return ExternalBoundaryArtifactFactory.appendTo(
                new JavaSourceArtifactExtractor().extract(projectRoot), "artifacts-1");
    }

    private List<Artifact> union() {
        return io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing.dropShadowedPlaceholders(
                ExternalBoundaryArtifactFactory.appendTo(
                        new JavaSourceArtifactExtractor().extract(projectRoot), "artifacts-1"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Run run() {
        List<Artifact> artifacts = union();
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new Run(artifacts, new JavaInheritanceLinkExtractor().extract(context), context);
    }

    private static List<Link> ofType(List<Link> links, String type) {
        return links.stream().filter(link -> type.equals(link.type())).toList();
    }

    private static List<Diagnostic> diagnostics(LinkContext context, String code) {
        return context.diagnostics().stream().filter(d -> code.equals(d.code())).toList();
    }

    // ---- US1 scenario 1: one record, one edge, real evidence ---------------------------------------

    @Test
    void anImplementsClauseNamingAnImportedExternalInterfaceMintsOneRecordAndOneEdge()
            throws IOException {
        write("src/main/java/com/acme/A.java", """
                package com.acme;
                import p.q.Ext;
                public class A implements Ext {}
                """);

        Run run = run();

        assertThat(run.artifacts()).filteredOn(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()))
                .singleElement()
                .satisfies(record -> {
                    assertThat(record.qualifiedName()).isEqualTo("p.q.Ext");
                    // The node carries no clause-derived kind: the EDGE type says "interface", which
                    // is what the clause fixes exactly.
                    assertThat(record.fields()).isEmpty();
                });
        assertThat(ofType(run.links(), JavaInheritanceLinkExtractor.IMPLEMENTS)).singleElement()
                .satisfies(link -> {
                    assertThat(link.sourceId()).isEqualTo("java.class:com.acme.A");
                    assertThat(link.targetId()).isEqualTo("external.java.type:p.q.Ext");
                    assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
                    assertThat(link.fields())
                            .containsEntry(JavaInheritanceLinkExtractor.PROVENANCE,
                                    "external-boundary:" + JavaExternalBoundaryFields.SINGLE_TYPE_IMPORT);
                    assertThat(link.evidence()).singleElement().satisfies(evidence -> {
                        assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/A.java");
                        assertThat(evidence.lineStart()).isEqualTo(3);
                    });
                });
    }

    // ---- both green-path `extends` shapes -----------------------------------------------------------

    @Test
    void aClassExtendingAnExternalClassMintsExtendsAndAnInterfaceExtendingOneMintsExtendsToo()
            throws IOException {
        write("src/main/java/com/acme/Sub.java", """
                package com.acme;
                import p.q.Base;
                public class Sub extends Base {}
                """);
        write("src/main/java/com/acme/Wider.java", """
                package com.acme;
                import p.q.Narrow;
                public interface Wider extends Narrow {}
                """);

        List<Link> extendsLinks = ofType(run().links(), JavaInheritanceLinkExtractor.EXTENDS);

        assertThat(extendsLinks).hasSize(2)
                .allSatisfy(link -> assertThat(link.confidence()).isEqualTo(Confidence.INFERRED))
                .extracting(Link::sourceId, Link::targetId)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "java.class:com.acme.Sub", "external.java.type:p.q.Base"),
                        org.assertj.core.groups.Tuple.tuple(
                                "java.interface:com.acme.Wider", "external.java.type:p.q.Narrow"));
        assertThat(ofType(run().links(), JavaInheritanceLinkExtractor.IMPLEMENTS)).isEmpty();
    }

    @Test
    void everyBoundaryEdgeReasonNamesTheQualificationArmSoItCanBeCheckedAgainstTheCensus()
            throws IOException {
        write("src/main/java/com/acme/Canonical.java", """
                package com.acme;
                public class Canonical implements p.q.Written {}
                """);

        assertThat(ofType(run().links(), JavaInheritanceLinkExtractor.IMPLEMENTS)).singleElement()
                .satisfies(link -> assertThat(link.fields())
                        .containsEntry(JavaInheritanceLinkExtractor.PROVENANCE,
                                "external-boundary:" + JavaExternalBoundaryFields.CANONICAL_NAME));
    }

    // ---- US1 scenario 2: two implementors, one record ----------------------------------------------

    @Test
    void twoImplementorsShareOneRecordAndEachKeepsItsOwnEdge() throws IOException {
        for (String name : List.of("A", "B")) {
            write("src/main/java/com/acme/" + name + ".java", """
                    package com.acme;
                    import p.q.Ext;
                    public class %s implements Ext {}
                    """.formatted(name));
        }

        Run run = run();

        // Feature 499: one contribution per implementing file, assembled into one record by the platform.
        assertThat(run.artifacts().stream().filter(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()))
                .map(Artifact::id).distinct()).containsExactly("external.java.type:p.q.Ext");
        assertThat(ofType(run.links(), JavaInheritanceLinkExtractor.IMPLEMENTS))
                .extracting(Link::sourceId)
                .containsExactlyInAnyOrder("java.class:com.acme.A", "java.class:com.acme.B");
    }

    // ---- US1 scenarios 3, 3a, 4, 5: the refusals ----------------------------------------------------

    @Test
    void aNameReachableOnlyThroughAnOnDemandImportMintsNothingAndSaysWhy() throws IOException {
        write("src/main/java/com/acme/C.java", """
                package com.acme;
                import p.q.*;
                public class C implements Ext {}
                """);

        Run run = run();

        assertThat(run.artifacts()).noneMatch(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()));
        assertThat(ofType(run.links(), JavaInheritanceLinkExtractor.IMPLEMENTS)).isEmpty();
        assertThat(diagnostics(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED))
                .singleElement()
                .satisfies(diagnostic -> {
                    assertThat(diagnostic.details())
                            .containsEntry(JavaExternalBoundaryFields.QUALIFICATION_OUTCOME,
                                    JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY);
                    assertThat(diagnostic.message())
                            .contains(JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY);
                });
    }

    @Test
    void aDottedNameUnderAStarImportMintsNothingWhileItsTwoDecidableFormsBothMint()
            throws IOException {
        write("src/main/java/com/acme/G.java", """
                package com.acme;
                import p.q.*;
                public class G implements Ext.Inner {}
                """);
        write("src/main/java/com/acme/H.java", """
                package com.acme;
                public class H implements p.q.Ext.Inner {}
                """);
        write("src/main/java/com/acme/I.java", """
                package com.acme;
                import p.q.Ext;
                public class I implements Ext.Inner {}
                """);

        Run run = run();

        // Feature 499: H and I each contribute; one id, the dotted name's decidable form.
        assertThat(run.artifacts().stream().filter(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()))
                .map(Artifact::qualifiedName).distinct()).containsExactly("p.q.Ext.Inner");
        assertThat(ofType(run.links(), JavaInheritanceLinkExtractor.IMPLEMENTS))
                .extracting(Link::sourceId)
                .containsExactlyInAnyOrder("java.class:com.acme.H", "java.class:com.acme.I");
        assertThat(diagnostics(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED))
                .singleElement()
                .satisfies(diagnostic -> assertThat(diagnostic.details())
                        .containsEntry(JavaExternalBoundaryFields.QUALIFICATION_OUTCOME,
                                JavaExternalBoundaryFields.ON_DEMAND_IMPORT_ONLY));
    }

    @Test
    void bothFormsOfAReservedPlatformSupertypeMintNothing() throws IOException {
        write("src/main/java/com/acme/D.java", """
                package com.acme;
                public class D extends java.io.IOException {}
                """);
        write("src/main/java/com/acme/E.java", """
                package com.acme;
                import java.io.Serializable;
                public class E implements Serializable {}
                """);

        Run run = run();

        assertThat(run.artifacts()).noneMatch(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()));
        assertThat(run.links()).isEmpty();
        assertThat(diagnostics(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED))
                .hasSize(2)
                .allSatisfy(diagnostic -> assertThat(diagnostic.details())
                        .containsEntry(JavaExternalBoundaryFields.QUALIFICATION_OUTCOME,
                                JavaExternalBoundaryFields.RESERVED_JAVA_NAMESPACE));
    }

    @Test
    void anInTreeSupertypeStillResolvesToTheProjectArtifactExactlyAsBefore() throws IOException {
        write("src/main/java/p/q/Ext.java", """
                package p.q;
                public interface Ext {}
                """);
        write("src/main/java/com/acme/F.java", """
                package com.acme;
                import p.q.Ext;
                public class F implements Ext {}
                """);

        Run run = run();

        assertThat(run.artifacts()).noneMatch(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()));
        assertThat(ofType(run.links(), JavaInheritanceLinkExtractor.IMPLEMENTS)).singleElement()
                .satisfies(link -> {
                    assertThat(link.targetId()).isEqualTo("java.interface:p.q.Ext");
                    assertThat(link.confidence()).isEqualTo(Confidence.EXACT);
                    assertThat(link.fields()).containsEntry(JavaInheritanceLinkExtractor.PROVENANCE,
                            JavaInheritanceLinkExtractor.SOURCE_DERIVED);
                });
    }

    // ---- a minting reference emits no unresolved diagnostic -----------------------------------------

    @Test
    void aMintingReferenceIsNotAlsoReportedAsUnresolved() throws IOException {
        write("src/main/java/com/acme/A.java", """
                package com.acme;
                import p.q.Ext;
                public class A implements Ext {}
                """);

        Run run = run();

        assertThat(diagnostics(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED))
                .describedAs("a name that just produced a node and an edge is not unresolved")
                .isEmpty();
    }

    /**
     * FR-010: a minting outcome must not also be reported as unresolved. A name nested inside an
     * in-tree type qualifies — the predicate cannot know it is in-tree — and the union rule then
     * removes it, so the diagnostic has to name the union's verdict rather than the arm that
     * qualified it. Otherwise one payload says the reference both did and did not produce a record.
     */
    @Test
    void aNameShadowedByAnInTreeDeclarationIsNotReportedUnderAMintingArm() throws IOException {
        write("src/main/java/p/q/Outer.java", """
                package p.q;
                public class Outer {}
                """);
        write("src/main/java/com/acme/A.java", """
                package com.acme;
                import p.q.Outer;
                public class A implements Outer.Inner {}
                """);

        Run run = run();

        assertThat(run.artifacts()).noneMatch(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()));
        assertThat(ofType(run.links(), JavaInheritanceLinkExtractor.IMPLEMENTS)).isEmpty();
        assertThat(diagnostics(run.context(), JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED))
                .singleElement()
                .satisfies(diagnostic -> {
                    assertThat(diagnostic.details())
                            .containsEntry(JavaExternalBoundaryFields.QUALIFICATION_OUTCOME,
                                    JavaExternalBoundaryFields.SHADOWED_BY_IN_TREE_DECLARATION);
                    assertThat(diagnostic.details()
                            .get(JavaExternalBoundaryFields.QUALIFICATION_OUTCOME))
                            .isNotIn(JavaExternalBoundaryFields.MINTING_OUTCOMES);
                });
    }

    /**
     * The producer-side gate, tested in the ORDER production runs it: the link extractor is handed a
     * union that still contains the shadowed placeholder, and must not mint toward it.
     *
     * <p>Without the gate the edge is minted, the shadowing rule then removes its target, and the
     * snapshot drops the link as dangling — one `graph_snapshot.dangling_link_dropped` per dropped
     * LINK, which feeds the agent-facing dangling-link detector. The shadowed-name counts on the five
     * measured corpora (489 / 265 / 1,233 / 2,368 / 590 on killbill / karaf / cxf / nifi / shopizer)
     * are a LOWER bound on that: a name attracts about ten edges on killbill. The graph stays
     * correct; the diagnostic surface does not.
     */
    @Test
    void noDeclarationEdgeIsMintedTowardAPlaceholderTheUnIONRuleWillDrop() throws IOException {
        write("src/main/java/p/q/Outer.java", """
                package p.q;
                public class Outer {}
                """);
        write("src/main/java/com/acme/A.java", """
                package com.acme;
                import p.q.Outer;
                public class A implements Outer.Inner {}
                """);

        List<Artifact> unfiltered = unionAsLinkExtractionSeesIt();
        assertThat(unfiltered)
                .describedAs("the placeholder IS present at link-extraction time — otherwise this "
                        + "test would pass with the gate deleted")
                .anyMatch(a -> "external.java.type:p.q.Outer.Inner".equals(a.id()));

        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "g"),
                query -> null, unfiltered, LinkExtractionScope.PROJECT_WIDE);

        assertThat(new JavaInheritanceLinkExtractor().extract(context))
                .filteredOn(link -> link.targetId().startsWith("external.java.type:"))
                .isEmpty();
    }
}
