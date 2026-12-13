package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 - arity is answered by the graph, with the right filter, and never by a stored field.
 *
 * <p>The row asked for a dispatch edge at arity 1. That is feature 064's extraction-time redirect,
 * which feature 274 retired in both lanes, so no dispatch edge is minted at ANY arity here. It also
 * asked for the counts to be recorded; storing them is unsound for a second, independent reason -
 * the producing pass is per-file-safe, so an incremental re-index recomputes a project-wide
 * aggregate over a subset of files and the stored number is quietly wrong while still reading as
 * exact.
 *
 * <p>The filter is the oracle, not an optimisation. {@code exits_repository} is ALSO incoming on a
 * boundary record, from the types that merely hold or accept the external type, so an unfiltered
 * walk mixes two populations. Every case below asserts the contrast rather than the filtered result
 * alone: a test that only checked the filtered number would pass for the wrong reason whenever the
 * two populations happen to coincide.
 */
class ExternalBoundaryArityTest {

    private static final Set<String> DECLARATION_TYPES =
            Set.of(JavaInheritanceLinkExtractor.EXTENDS, JavaInheritanceLinkExtractor.IMPLEMENTS);

    @TempDir
    Path projectRoot;

    private record Graph(List<Artifact> artifacts, List<Link> links) {

        List<Link> incoming(String targetId) {
            return links.stream().filter(link -> targetId.equals(link.targetId())).toList();
        }

        List<String> subtypesOf(String targetId) {
            return incoming(targetId).stream()
                    .filter(link -> DECLARATION_TYPES.contains(link.type()))
                    .map(Link::sourceId).sorted().toList();
        }

        List<String> unfilteredNeighboursOf(String targetId) {
            return incoming(targetId).stream().map(Link::sourceId).sorted().toList();
        }

        List<Link> outgoing(String sourceId) {
            return links.stream().filter(link -> sourceId.equals(link.sourceId())).toList();
        }
    }

    /**
     * The union as PRODUCTION assembles it: the extractor's artifacts plus the boundary records, run
     * through the platform's placeholder-shadowing rule. Applying that rule here is not decoration —
     * the producer mints a record for every qualifying name without asking what is in the project,
     * and the union filter is where a name this repository DOES declare is removed. A helper that
     * skipped it would be testing a graph the indexer never builds.
     */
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

    private Graph graph() {
        List<Artifact> artifacts = union();
        LinkContext context = new LinkContext(
                new ProjectProfile("t", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                        Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new java.util.ArrayList<>();
        links.addAll(new JavaInheritanceLinkExtractor().extract(context));
        links.addAll(new JavaExternalBoundaryLinkExtractor().extract(context));
        return new Graph(artifacts, List.copyOf(links));
    }

    private void writeHolder(String name) throws IOException {
        write("src/main/java/com/acme/" + name + ".java", """
                package com.acme;
                import p.q.Ext;
                public class %s {
                    private Ext held;
                }
                """.formatted(name));
    }

    private void writeImplementor(String name) throws IOException {
        write("src/main/java/com/acme/" + name + ".java", """
                package com.acme;
                import p.q.Ext;
                public class %s implements Ext {}
                """.formatted(name));
    }

    @Test
    void zeroSubtypesIsAnAnswerRatherThanAMissingPath() throws IOException {
        writeHolder("Holder");

        Graph graph = graph();
        String boundary = "external.java.type:p.q.Ext";

        assertThat(graph.subtypesOf(boundary)).isEmpty();
        // ...and the unfiltered walk returns the holder, which is not a subtype. The node is
        // reachable and names the FQN, so the chain terminates with a statement instead of no path.
        assertThat(graph.unfilteredNeighboursOf(boundary))
                .containsExactly("java.class:com.acme.Holder");
        assertThat(graph.artifacts()).anyMatch(a -> boundary.equals(a.id()));
    }

    @Test
    void exactlyOneSubtypeIsReturnedAndNoDispatchEdgeIsMinted() throws IOException {
        writeImplementor("Only");
        writeHolder("Holder");

        Graph graph = graph();
        String boundary = "external.java.type:p.q.Ext";

        assertThat(graph.subtypesOf(boundary)).containsExactly("java.class:com.acme.Only");
        assertThat(graph.unfilteredNeighboursOf(boundary))
                .containsExactly("java.class:com.acme.Holder", "java.class:com.acme.Only");
        assertThat(graph.outgoing(boundary))
                .describedAs("arity 1 is exactly where feature 064's retired redirect would fire")
                .isEmpty();
    }

    @Test
    void twoSubtypesAreBothReturnedAndStillNoDispatchEdgeIsMinted() throws IOException {
        writeImplementor("First");
        writeImplementor("Second");

        Graph graph = graph();
        String boundary = "external.java.type:p.q.Ext";

        assertThat(graph.subtypesOf(boundary))
                .containsExactly("java.class:com.acme.First", "java.class:com.acme.Second");
        assertThat(graph.outgoing(boundary)).isEmpty();
    }

    @Test
    void anUnfilteredWalkAnswersADifferentQuestionAndTheDifferenceIsVisible() throws IOException {
        writeImplementor("Only");
        writeHolder("HolderOne");
        writeHolder("HolderTwo");

        Graph graph = graph();
        String boundary = "external.java.type:p.q.Ext";

        assertThat(graph.subtypesOf(boundary)).hasSize(1);
        assertThat(graph.unfilteredNeighboursOf(boundary)).hasSize(3);
        // Stated as an inequality, so a change that made the two coincide would fail here rather
        // than quietly turn the filter into a no-op.
        assertThat(graph.subtypesOf(boundary)).isNotEqualTo(graph.unfilteredNeighboursOf(boundary));
    }

    @Test
    void noBoundaryRecordEverOriginatesAnEdgeAtAnyArity() throws IOException {
        writeImplementor("First");
        writeImplementor("Second");
        writeHolder("Holder");
        write("src/main/java/com/acme/Lonely.java", """
                package com.acme;
                import p.q.Nobody;
                public class Lonely {
                    private Nobody held;
                }
                """);

        Graph graph = graph();

        // Feature 499: one contribution per (FQN, referencing file), assembled by the platform; count ids.
        List<Artifact> records = graph.artifacts().stream()
                .filter(a -> JavaExternalBoundaryFields.KIND.equals(a.kind())).toList();
        assertThat(records.stream().map(Artifact::id).distinct())
                .containsExactlyInAnyOrder("external.java.type:p.q.Ext", "external.java.type:p.q.Nobody");
        assertThat(records).allSatisfy(record -> assertThat(graph.outgoing(record.id())).isEmpty());
    }

    @Test
    void noBoundaryRecordCarriesACountLikeField() throws IOException {
        writeImplementor("First");
        writeImplementor("Second");
        writeHolder("Holder");

        assertThat(graph().artifacts())
                .filteredOn(a -> JavaExternalBoundaryFields.KIND.equals(a.kind()))
                .isNotEmpty()
                .allSatisfy(record -> assertThat(record.fields())
                        .describedAs("a project-wide aggregate stored by a per-file-safe producer is "
                                + "stale by construction after an incremental re-index")
                        .isEmpty());
    }
}
