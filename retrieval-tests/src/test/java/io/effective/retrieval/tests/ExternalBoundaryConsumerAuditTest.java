package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 - the consumers of the surfaces a boundary record newly appears on.
 *
 * <p>Widening what {@code extends} / {@code implements} can point at, and adding a kind with no
 * source location, changes what several existing surfaces see. Each row of the plan's consumer audit
 * is discharged by a test rather than by a reading: a reading of `find_unreferenced` would have
 * concluded "boundary records always have an incoming edge, so it cannot report them", which is true
 * and is exactly the kind of true-by-construction claim that stops being true after a refactor.
 */
class ExternalBoundaryConsumerAuditTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/acme/Holder.java",
                "package com.acme;\n"
                        + "import org.vendor.api.Ext;\n"
                        + "public class Holder {\n"
                        + "  private Ext held;\n"
                        + "}\n");
        write("src/main/java/com/acme/Impl.java",
                "package com.acme;\n"
                        + "import org.vendor.api.Ext;\n"
                        + "public class Impl implements Ext {\n"
                        + "  public String run() { return \"x\"; }\n"
                        + "}\n");
    }

    private RetrievalService index() throws Exception {
        List<RetrievalPlugin> plugins = List.of(new JavaSourceRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    private static final String BOUNDARY = "external.java.type:org.vendor.api.Ext";

    @Test
    void aSourceFragmentRequestOnABoundaryRecordFailsHonestlyInsteadOfReturningTheReferencingFile()
            throws Exception {
        writeFixture();
        RetrievalService service = index();

        FragmentResult result = service.getCodeFragment(projectRoot, BOUNDARY, null, 3, 32 * 1024);

        assertThat(result.content())
                .describedAs("the referencing file's text would be a fabricated body for a type this "
                        + "repository does not declare")
                .isNull();
        assertThat(result.path()).isNull();
        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("fragment.no_location");
            assertThat(diagnostic.message()).contains("declares no source location of its own");
        });
    }

    @Test
    void everyBoundaryRecordHasAtLeastOneIncomingEdgeSoNoneIsEverReportedUnreferenced()
            throws Exception {
        writeFixture();
        RetrievalService service = index();
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        List<String> boundaryIds = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .filter(a -> "external.java.type".equals(a.kind()))
                .map(Artifact::id).toList();
        assertThat(boundaryIds).isNotEmpty();

        FindUnreferencedResult result = service.findUnreferenced(new FindUnreferencedRequest(
                "no_incoming", null, "external.java.type", null, null, "200", null, null));

        // The property is structural - a record is minted only from a position that also mints an
        // edge - and this is where that structure is checked rather than assumed. An edgeless
        // boundary record would be reported here as unreferenced in-tree code, which is false about
        // a type that has no in-tree declaration to be unreferenced in the first place.
        assertThat(result.entries()).isEmpty();
    }

    @Test
    void theInheritanceEdgeSetStillPointsAtProjectArtifactsWhereItDidBefore() throws Exception {
        write("src/main/java/com/acme/Contract.java",
                "package com.acme;\npublic interface Contract {}\n");
        write("src/main/java/com/acme/InTree.java",
                "package com.acme;\npublic class InTree implements Contract {}\n");
        writeFixture();
        index();
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        List<Link> implementsLinks = StreamSupport.stream(snapshot.artifacts().spliterator(), false)
                .flatMap(artifact -> StreamSupport.stream(
                        snapshot.linksFrom(artifact.id()).spliterator(), false))
                .filter(link -> "implements".equals(link.type())).toList();

        assertThat(implementsLinks).extracting(Link::targetId)
                .containsExactlyInAnyOrder("java.interface:com.acme.Contract", BOUNDARY);
    }

    /**
     * O-3 from the final review: the no-orphan assertion above has no positive control, so a future
     * change that silently excluded this kind from `find_unreferenced` would leave it green.
     *
     * <p>The first attempt at this control did not work, and the way it failed is the point. It
     * asked for `no_test` — a mode the kind does not satisfy — and asserted the coded refusal. But
     * `kind_not_coverable` is computed from the mode and kind <b>strings alone</b>, before a single
     * artifact is enumerated, so a kind that exists nowhere produces the identical diagnostic. It
     * asserted a string round-trip and called it a surface.
     *
     * <p>This one enumerates. `no_incoming` with `linkType=calls` asks for artifacts of this kind
     * with no incoming `calls` edge — which every boundary record satisfies, because its incoming
     * edges are `implements` / `extends` / `exits_repository` and never `calls`. So the surface must
     * report them, which requires the kind filter to admit the kind, the scan to reach a
     * source-less artifact, and an entry to render for one. Substituting a kind that does not exist
     * returns an empty page, so this assertion discriminates.
     */
    @Test
    void findUnreferencedEnumeratesThisKindRatherThanSilentlyExcludingIt() throws Exception {
        writeFixture();
        RetrievalService service = index();

        FindUnreferencedResult reported = service.findUnreferenced(new FindUnreferencedRequest(
                "no_incoming", "calls", "external.java.type", null, null, "200", null, null));

        assertThat(reported.entries()).extracting(FindUnreferencedResult.Entry::artifactId)
                .describedAs("a boundary record has no incoming `calls` edge, so this mode must "
                        + "reach and render it — the enumeration the previous control never ran")
                .contains(BOUNDARY);

        FindUnreferencedResult nonexistentKind = service.findUnreferenced(new FindUnreferencedRequest(
                "no_incoming", "calls", "kind.that.does.not.exist", null, null, "200", null, null));
        assertThat(nonexistentKind.entries())
                .describedAs("the control above must not be satisfiable by any kind string")
                .isEmpty();
    }

    /**
     * O-4 from the final review: the plan's consumer audit lists the graph-expansion reranker and
     * this discharges it — but not with the claim the first fold made. `exits_repository` is in
     * neither scope set, so the <b>usage</b> channel is unreachable from reranking. The
     * <b>declaration</b> channel is not: `implements` and `extends` are both in
     * {@code IMPL_SCOPED_LINK_TYPES}, and those are exactly the edges FR-006 points at a boundary
     * record. So under the opt-in `implExpand` a reverse walk from a boundary seed reaches its
     * in-tree implementors, which is a gain and was the audit's original reading.
     *
     * <p>Both sets are pinned, and the second assertion is why this javadoc says "both". An earlier
     * version asserted `effectiveScope(RetrievalControls.defaults())` — but `defaults()` has
     * `graphExpand=false` and `implExpand=false`, so `effectiveScope` unions nothing and the
     * assertion ran against an **empty set**. `SCOPED_LINK_TYPES` was never read: adding
     * `exits_repository` to it left the whole class green, which is exactly the drift the row claims
     * to guard. The scope is now taken with both flags ON — the only posture in which BOTH sets are
     * live at once (`graphExpand` alone makes `SCOPED_LINK_TYPES` live on its own), so it is the one
     * that exercises the union this assertion is about.
     */
    @Test
    void theGraphExpansionRerankerWalksTheDeclarationChannelButNeverTheUsageChannelsEdge() {
        assertThat(io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker
                .IMPL_SCOPED_LINK_TYPES)
                .describedAs("`implements`/`extends` DO reach boundary records; only the usage "
                        + "channel's edge type is absent from reranking")
                .containsExactlyInAnyOrder("implements", "overrides", "extends")
                .doesNotContain("exits_repository");
        assertThat(io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker
                .SCOPED_LINK_TYPES)
                .describedAs("the default-scope set is the one a later feature would extend to put "
                        + "the usage channel into ordinary search reranking")
                .doesNotContain("exits_repository");
        assertThat(io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker
                .effectiveScope(io.effective.retrieval.core.api.model.RetrievalControls.defaults()
                        .withGraphExpand(true).withImplExpand(true), java.util.Set.of()))
                .describedAs("both arms live at once — the union still never admits the usage edge")
                .doesNotContain("exits_repository")
                .contains("implements", "extends");
    }
}
