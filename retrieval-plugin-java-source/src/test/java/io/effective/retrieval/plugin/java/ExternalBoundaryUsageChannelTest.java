package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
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
 * Feature 348 - the usage channel: one {@code exits_repository} edge per (in-tree type, external
 * FQN), from the five stored member declared-type fields.
 *
 * <p>Each of the five positions gets its own case. They are read from five different artifact fields
 * on three different artifact kinds, so a suite that covered {@code fieldType} alone would pass with
 * four of them unread.
 */
class ExternalBoundaryUsageChannelTest {

    @TempDir
    Path projectRoot;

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

    private List<Link> links() {
        List<Artifact> artifacts = union();
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        return new JavaExternalBoundaryLinkExtractor().extract(context);
    }

    // ---- one case per stored position ---------------------------------------------------------------

    @Test
    void aFieldTypeReachesOutsideTheRepository() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                import p.q.Held;
                public class Holder {
                    private Held held;
                }
                """);

        assertThat(links()).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo(JavaExternalBoundaryFields.EXITS_REPOSITORY);
            assertThat(link.sourceId()).isEqualTo("java.class:com.acme.Holder");
            assertThat(link.targetId()).isEqualTo("external.java.type:p.q.Held");
            assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(link.reason()).contains(ExternalTypeReferences.FIELD_TYPE)
                    .contains(JavaExternalBoundaryFields.SINGLE_TYPE_IMPORT);
            assertThat(link.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/acme/Holder.java");
                assertThat(evidence.lineStart()).isEqualTo(4);
            });
        });
    }

    @Test
    void aReturnTypeReachesOutsideTheRepository() throws IOException {
        write("src/main/java/com/acme/Maker.java", """
                package com.acme;
                import p.q.Made;
                public class Maker {
                    public Made make() { return null; }
                }
                """);

        assertThat(links()).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo("external.java.type:p.q.Made");
            assertThat(link.reason()).contains(ExternalTypeReferences.RETURN_TYPE);
        });
    }

    @Test
    void aParameterTypeReachesOutsideTheRepository() throws IOException {
        write("src/main/java/com/acme/Taker.java", """
                package com.acme;
                import p.q.Given;
                public class Taker {
                    public void take(Given given) { }
                }
                """);

        assertThat(links()).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo("external.java.type:p.q.Given");
            assertThat(link.reason()).contains(ExternalTypeReferences.PARAMETER_TYPES);
        });
    }

    @Test
    void aThrowsTypeReachesOutsideTheRepository() throws IOException {
        write("src/main/java/com/acme/Thrower.java", """
                package com.acme;
                import p.q.Boom;
                public class Thrower {
                    public void go() throws Boom { }
                }
                """);

        assertThat(links()).singleElement().satisfies(link -> {
            assertThat(link.targetId()).isEqualTo("external.java.type:p.q.Boom");
            assertThat(link.reason()).contains(ExternalTypeReferences.THROWS_TYPES);
        });
    }

    @Test
    void aRecordComponentTypeReachesOutsideTheRepository() throws IOException {
        write("src/main/java/com/acme/Point.java", """
                package com.acme;
                import p.q.Coordinate;
                public record Point(Coordinate x) {}
                """);

        // A record carries the component type on the component artifact AND the same name on its own
        // canonical-constructor parameter list, which is why the dedup below is not academic.
        assertThat(links()).singleElement().satisfies(link -> {
            assertThat(link.sourceId()).isEqualTo("java.record:com.acme.Point");
            assertThat(link.targetId()).isEqualTo("external.java.type:p.q.Coordinate");
        });
    }

    // ---- US2 scenarios ------------------------------------------------------------------------------

    @Test
    void fivePositionsNamingOneExternalTypeProduceOneEdgeAtTheEarliestSite() throws IOException {
        write("src/main/java/com/acme/Wide.java", """
                package com.acme;
                import p.q.Ext;
                public class Wide {
                    private Ext held;
                    public Ext make() { return null; }
                    public void take(Ext given) { }
                    public void go() throws Ext { }
                }
                """);
        // The fifth position lives on a record, so it needs its own declaring type; asserted below
        // as a SECOND edge rather than folded in, since dedup is per (declaring type, FQN).
        write("src/main/java/com/acme/Point.java", """
                package com.acme;
                import p.q.Ext;
                public record Point(Ext component) {}
                """);

        assertThat(links()).hasSize(2);
        assertThat(links()).filteredOn(link -> "java.record:com.acme.Point".equals(link.sourceId()))
                .describedAs("componentType is the fifth position and it deduplicates too")
                .hasSize(1);
        assertThat(links()).filteredOn(link -> "java.class:com.acme.Wide".equals(link.sourceId()))
                .singleElement().satisfies(link -> {
            assertThat(link.sourceId()).isEqualTo("java.class:com.acme.Wide");
            assertThat(link.evidence()).singleElement()
                    .satisfies(evidence -> assertThat(evidence.lineStart())
                            .describedAs("the earliest of the four sites, not an arbitrary one")
                            .isEqualTo(4));
        });
    }

    @Test
    void twoTypesNamingTheSameExternalTypeEachGetTheirOwnEdge() throws IOException {
        for (String name : List.of("One", "Two")) {
            write("src/main/java/com/acme/" + name + ".java", """
                    package com.acme;
                    import p.q.Ext;
                    public class %s {
                        private Ext held;
                    }
                    """.formatted(name));
        }

        assertThat(links()).hasSize(2).extracting(Link::sourceId)
                .containsExactlyInAnyOrder("java.class:com.acme.One", "java.class:com.acme.Two");
    }

    @Test
    void aProjectLocalMemberTypeMintsNothing() throws IOException {
        write("src/main/java/p/q/Held.java", """
                package p.q;
                public class Held {}
                """);
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                import p.q.Held;
                public class Holder {
                    private Held held;
                }
                """);

        assertThat(links()).isEmpty();
    }

    @Test
    void aGenericMemberTypeTargetsTheRawBoundaryWhileArraysAndPrimitivesMintNothing()
            throws IOException {
        write("src/main/java/com/acme/Generic.java", """
                package com.acme;
                import p.q.Ext;
                public class Generic {
                    private Ext<String> parameterised;
                }
                """);
        write("src/main/java/com/acme/Arrays.java", """
                package com.acme;
                import p.q.Other;
                public class Arrays {
                    private Other[] many;
                    private int count;
                }
                """);

        assertThat(links()).singleElement().satisfies(link -> {
            assertThat(link.sourceId()).isEqualTo("java.class:com.acme.Generic");
            assertThat(link.targetId()).isEqualTo("external.java.type:p.q.Ext");
        });
    }

    @Test
    void aMemberTypeReachableOnlyThroughAnOnDemandImportMintsNothingAndEmitsNoDiagnostic()
            throws IOException {
        write("src/main/java/com/acme/Starred.java", """
                package com.acme;
                import p.q.*;
                public class Starred {
                    private Ext held;
                }
                """);

        List<Artifact> artifacts = union();
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);

        assertThat(new JavaExternalBoundaryLinkExtractor().extract(context)).isEmpty();
        // The usage channel is census-only: `java.external_dependency_target` is a CALL-SITE code and
        // this extractor never looks at a call, so attaching a refusal to it would state a false
        // provenance and a fresh code would fire once per unqualifiable member type in a corpus.
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void anExternalTypeWithNoInTreeSubtypeStillGetsItsRecordAndItsEdge() throws IOException {
        write("src/main/java/com/acme/Only.java", """
                package com.acme;
                import p.q.NobodyImplements;
                public class Only {
                    private NobodyImplements held;
                }
                """);

        // The zero-implementor case is 78.7% of external FQNs on the census corpora, and it is the
        // row's own "the chain continues outside this index" rung. A design that could not mint here
        // would lose four boundary records in five.
        assertThat(links()).singleElement().satisfies(link ->
                assertThat(link.targetId()).isEqualTo("external.java.type:p.q.NobodyImplements"));
    }

    @Test
    void aLocalVariableTypeMintsNothingWhichIsTheStatedV1Narrowing() throws IOException {
        write("src/main/java/com/acme/Local.java", """
                package com.acme;
                import p.q.OnlyLocal;
                public class Local {
                    public void run() {
                        OnlyLocal value = null;
                    }
                }
                """);

        assertThat(links()).isEmpty();
    }

    @Test
    void noEdgeIsMintedWhenNoBoundaryRecordExists() throws IOException {
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                import p.q.Held;
                public class Holder {
                    private Held held;
                }
                """);

        // The artifacts WITHOUT the boundary records: the extractor must decline rather than emit an
        // edge whose target does not exist. A dangling link is dropped silently downstream, so the
        // refusal has to happen here where it is visible.
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "g"),
                query -> null, new JavaSourceArtifactExtractor().extract(projectRoot),
                LinkExtractionScope.PROJECT_WIDE);

        assertThat(new JavaExternalBoundaryLinkExtractor().extract(context)).isEmpty();
    }

    /** The usage channel's half of the same gate, in the same production order. */
    @Test
    void noUsageEdgeIsMintedTowardAPlaceholderTheUnionRuleWillDrop() throws IOException {
        write("src/main/java/p/q/Outer.java", """
                package p.q;
                public class Outer {}
                """);
        write("src/main/java/com/acme/Holder.java", """
                package com.acme;
                import p.q.Outer;
                public class Holder {
                    private Outer.Inner held;
                }
                """);

        List<Artifact> unfiltered = unionAsLinkExtractionSeesIt();
        assertThat(unfiltered)
                .describedAs("the placeholder IS present at link-extraction time")
                .anyMatch(a -> "external.java.type:p.q.Outer.Inner".equals(a.id()));

        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "g"),
                query -> null, unfiltered, LinkExtractionScope.PROJECT_WIDE);

        assertThat(new JavaExternalBoundaryLinkExtractor().extract(context)).isEmpty();
    }
}
