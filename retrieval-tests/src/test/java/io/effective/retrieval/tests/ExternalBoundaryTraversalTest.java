package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 348 (ROADMAP #185) - the chain the feature exists to restore, walked through the REAL
 * indexing coordinator and the REAL traverse surface.
 *
 * <p>The Killbill shape in miniature: a resource type holds an external API as a constructor
 * parameter and a field, an implementation of that API lives in the tree, and nothing joins them.
 * Before this feature the traversal from the resource method to the implementation returns no path
 * at all - which reads as "there is no such chain" rather than "the chain leaves the index here".
 *
 * <p>Three hops, and each is an ordinary edge: {@code declares} in reverse to the declaring type,
 * {@code exits_repository} out to the boundary record, {@code implements} in reverse to the
 * implementor. Nothing about the query is special, which is the point - the default link-type filter
 * already admits every non-lexical type.
 */
class ExternalBoundaryTraversalTest {

    @TempDir
    Path projectRoot;

    private static final String RESOURCE_METHOD =
            "java.method:com.acme.rest.AccountResource#getAccount(String)";
    private static final String RESOURCE_TYPE = "java.class:com.acme.rest.AccountResource";
    private static final String BOUNDARY = "external.java.type:org.vendor.api.AccountUserApi";
    private static final String IMPLEMENTOR = "java.class:com.acme.impl.DefaultAccountUserApi";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/acme/rest/AccountResource.java",
                "package com.acme.rest;\n"
                        + "import org.vendor.api.AccountUserApi;\n"
                        + "public class AccountResource {\n"
                        + "  private final AccountUserApi accountUserApi;\n"
                        + "  public AccountResource(AccountUserApi accountUserApi) {\n"
                        + "    this.accountUserApi = accountUserApi;\n"
                        + "  }\n"
                        + "  public String getAccount(String id) {\n"
                        + "    return accountUserApi.getAccountById(id);\n"
                        + "  }\n"
                        + "}\n");
        write("src/main/java/com/acme/impl/DefaultAccountUserApi.java",
                "package com.acme.impl;\n"
                        + "import org.vendor.api.AccountUserApi;\n"
                        + "public class DefaultAccountUserApi implements AccountUserApi {\n"
                        + "  public String getAccountById(String id) { return id; }\n"
                        + "}\n");
    }

    private RetrievalService index() throws Exception {
        List<RetrievalPlugin> plugins = List.of(new JavaSourceRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
        // Without this the service reports STALE and every read short-circuits, which looks exactly
        // like "the feature produced nothing" while the snapshot on disk is complete.
        service.loadStoredIndex(projectRoot);
        return service;
    }

    private static RetrievalService.TraverseResult walk(RetrievalService service, String from,
            String to, Set<String> linkTypes, RetrievalService.TraverseDirection direction) {
        return service.traverse(new RetrievalService.TraverseQuery(from, to,
                RetrievalService.TRAVERSE_DEFAULT_MAX_DEPTH, RetrievalService.TRAVERSE_DEFAULT_MAX_PATHS,
                linkTypes, direction));
    }

    @Test
    void theChainFromTheResourceMethodToTheImplementationIsThreeHopsThroughTheBoundaryRecord()
            throws Exception {
        writeFixture();
        RetrievalService service = index();

        RetrievalService.TraverseResult result =
                walk(service, RESOURCE_METHOD, IMPLEMENTOR, Set.of(),
                        RetrievalService.TraverseDirection.BOTH);

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.paths()).anySatisfy(path -> {
            assertThat(path.artifactIds())
                    .containsExactly(RESOURCE_METHOD, RESOURCE_TYPE, BOUNDARY, IMPLEMENTOR);
            assertThat(path.linkTypes()).containsExactly("declares", "exits_repository", "implements");
        });
    }

    @Test
    void theSameWalkWithTheBOUNDARYTARGETINGEdgesExcludedFindsNoPathAtAll() throws Exception {
        writeFixture();
        RetrievalService service = index();

        // The before-state, expressed as a filter rather than as a second index. `implements` and
        // `exits_repository` are both excluded because both can target a boundary record in this
        // fixture; `extends` stays in scope only because nothing here uses it, and it is equally
        // boundary-capable in general.
        RetrievalService.TraverseResult withoutBoundaryEdges = walk(service, RESOURCE_METHOD,
                IMPLEMENTOR, Set.of("declares", "calls", "overrides", "extends"),
                RetrievalService.TraverseDirection.BOTH);

        assertThat(withoutBoundaryEdges.paths()).isEmpty();
    }

    @Test
    void aForwardOnlyWalkDoesNotReachTheImplementorBecauseTwoOfTheThreeHopsRunTheOtherWay()
            throws Exception {
        writeFixture();
        RetrievalService service = index();

        assertThat(walk(service, RESOURCE_METHOD, IMPLEMENTOR, Set.of(),
                RetrievalService.TraverseDirection.FORWARD).paths())
                .describedAs("direction BOTH is load-bearing, not incidental")
                .isEmpty();
    }

    @Test
    void aWalkFilteredToTheDeclarationChannelReturnsTheImplementorAndNotTheHolder()
            throws Exception {
        writeFixture();
        RetrievalService service = index();

        RetrievalService.TraverseResult subtypes = walk(service, BOUNDARY, null,
                Set.of("extends", "implements"), RetrievalService.TraverseDirection.REVERSE);
        RetrievalService.TraverseResult everything = walk(service, BOUNDARY, null, Set.of(),
                RetrievalService.TraverseDirection.REVERSE);

        assertThat(subtypes.paths()).isNotEmpty();
        assertThat(subtypes.paths()).allSatisfy(path ->
                assertThat(path.artifactIds()).containsExactly(BOUNDARY, IMPLEMENTOR));
        // The unfiltered walk also returns the type that merely HOLDS the external API. That is a
        // different question, and reading arity off it would answer the wrong one.
        assertThat(everything.paths()).extracting(path -> path.artifactIds().get(1))
                .contains(RESOURCE_TYPE, IMPLEMENTOR);
    }

    @Test
    void theBoundaryRecordCarriesNoSourceLocationAndNoFields() throws Exception {
        writeFixture();
        RetrievalService service = index();

        assertThat(service.getArtifact(BOUNDARY)).isPresent().get().satisfies(record -> {
            // The producer emits null; the search index stores an absent keyword as "" and hands
            // that back. Both say the same thing - the record claims no source location of its own -
            // and this asserts what the SERVED artifact carries rather than what the factory made.
            // The strict null is pinned at the producer, in ExternalBoundaryRecordTest.
            assertThat(record.sourceLocation()).isNullOrEmpty();
            // EXACTLY the core-assigned role and nothing else. The producer contributes no field at
            // all (FR-004a); core stamps an architectural role on every artifact of every kind, and
            // `role.unknown` is the honest one for a type this repository does not declare. Asserted
            // as an exact map rather than "does not contain a count", so a field added later fails
            // here instead of passing a check that only looks for the names we thought of.
            assertThat(record.fields()).containsExactly(
                    java.util.Map.entry("architecturalRole", "role.unknown"));
            assertThat(record.qualifiedName()).isEqualTo("org.vendor.api.AccountUserApi");
        });
    }
}
