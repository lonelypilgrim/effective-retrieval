package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.search.GraphExpansionReranker;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 528 (T005; US1 AS1, US2 AS1, RC-003): the end-to-end order oracle. Over a real tree indexed by the shipped
 * plugin set, a search that seeds an interface-declared JAX-RS resource method (syncope's shape) reaches two appendix
 * rows tied on score and coupling: the method's endpoint, through the declared follow {@code jaxrs.endpoint.handled_by}
 * (INFERRED, because the resource is declared on the interface), and its one caller, through {@code calls} (INFERRED,
 * through an interface-typed field). The served default serves the endpoint first; {@code alphabetical} serves the caller first,
 * because {@code java.method:} sorts before {@code jaxrs.endpoint:}, which is also the pre-528 default order. Quota and
 * cap membership are proven by {@code GraphExpansionDeclaredFollowTieBreakTest} and the syncope panel (SC-001).
 * Synthetic {@code com.acme} only.
 */
class DeclaredFollowTieBreakServedFixtureTest {

    static final String TRACK = "java.method:com.acme.shipping.ShipmentApi#track(String)";
    static final String ENDPOINT = "jaxrs.endpoint:com.acme.shipping.ShipmentApi#track(String)";
    static final String CALLER = "java.method:com.acme.shipping.Dispatcher#run()";
    static final String QUERY = "Parcel";
    /** The coupling degree's population: the frozen appendix scope plus every follow the shipped plugins declare. */
    static final Set<String> WALKED = walked();

    @TempDir
    Path projectRoot;

    private RetrievalService service;
    private GraphSnapshot snapshot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    @BeforeEach
    void indexTheFixture() throws Exception {
        // The resource method is found by its return type, which neither the endpoint's text nor the caller carries.
        write("src/main/java/com/acme/shipping/Parcel.java", "package com.acme.shipping;\npublic class Parcel {\n}\n");
        write("src/main/java/com/acme/shipping/ShipmentApi.java", """
                package com.acme.shipping;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.PathParam;

                @Path("/shipments")
                public interface ShipmentApi {
                    @GET
                    @Path("/{ref}")
                    Parcel track(@PathParam("ref") String ref);
                }
                """);
        write("src/main/java/com/acme/shipping/ShipmentService.java", """
                package com.acme.shipping;

                public class ShipmentService implements ShipmentApi {
                    @Override
                    public Parcel track(String ref) {
                        return null;
                    }
                }
                """);
        write("src/main/java/com/acme/shipping/Dispatcher.java", """
                package com.acme.shipping;

                public class Dispatcher {
                    private final ShipmentApi api;

                    public Dispatcher(ShipmentApi api) {
                        this.api = api;
                    }

                    public void run() {
                        api.track("1");
                    }
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        Invocation index = cli("index", projectRoot.toString(), "--format", "json");
        assertThat(index.exit()).as(index.err()).isZero();
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    @Test
    void theServedDefaultPutsTheEndpointAheadOfTheTiedCaller() {
        // Preconditions, so the order below can only be the declared-follow step: the seed is lexical and neither row
        // is; each row has exactly one in-scope link into the page's rows (coupling 1); both scores are equal.
        List<RankedResult> off = mcp(QUERY, null, false).data();
        assertThat(ids(off)).contains(TRACK).doesNotContain(ENDPOINT, CALLER);
        assertThat(graphRows(off)).isEmpty();
        assertThat(inScopeLinksIntoThePage(ENDPOINT, off)).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("jaxrs.endpoint.handled_by", TRACK));
        assertThat(inScopeLinksIntoThePage(CALLER, off)).extracting(Link::type, Link::targetId)
                .containsExactly(tuple("calls", TRACK));

        List<RankedResult> page = mcp(QUERY, null, true).data();
        List<RankedResult> graph = graphRows(page);
        // Both rows are one INFERRED hop from the same seed, so each scores exactly seed score x 0.85.
        double inferredFromTrack = page.stream().filter(r -> r.artifactId().equals(TRACK)).findFirst().orElseThrow()
                .score() * Confidence.INFERRED.weight();

        assertThat(ids(graph)).containsExactly(ENDPOINT, CALLER);
        assertThat(graph).extracting(RankedResult::score).containsExactly(inferredFromTrack, inferredFromTrack);
        assertThat(graph).extracting(RankedResult::explanation).containsExactly(
                "graph-expanded from " + TRACK + " via jaxrs.endpoint.handled_by (INFERRED)",
                "graph-expanded from " + TRACK + " via calls (INFERRED)");
    }

    @Test
    void theAlphabeticalRuleKeepsTheIdOrder() {
        List<RankedResult> graph = graphRows(mcp(QUERY, "alphabetical", true).data());

        assertThat(ids(graph)).containsExactly(CALLER, ENDPOINT);
    }

    @Test
    void cliAndMcpServeTheSameBytesUnderEitherRule() {
        String served = ResponseJson.toJson(SearchArtifactsTool.toPayload(mcp(QUERY, null, true), DetailLevel.FULL));
        String alphabetical = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(mcp(QUERY, "alphabetical", true), DetailLevel.FULL));

        Invocation cliServed = cli("search", QUERY, "--detailLevel", "full", "--format", "json");
        Invocation cliAlphabetical = cli("search", QUERY, "--detailLevel", "full", "--format", "json",
                "--tie-break", "alphabetical");

        assertThat(cliServed.exit()).as(cliServed.err()).isZero();
        assertThat(cliAlphabetical.exit()).as(cliAlphabetical.err()).isZero();
        assertThat(cliServed.out().stripTrailing()).isEqualTo(served);
        assertThat(cliAlphabetical.out().stripTrailing()).isEqualTo(alphabetical);
        assertThat(served.indexOf(ENDPOINT)).isLessThan(served.indexOf(CALLER));
        assertThat(alphabetical.indexOf(CALLER)).isLessThan(alphabetical.indexOf(ENDPOINT));
    }

    // ---------------------------------------------------------------------------------- helpers

    private static Set<String> walked() {
        Set<String> walked = new HashSet<>(GraphExpansionReranker.SCOPED_LINK_TYPES);
        walked.addAll(RetrievalRuntimeFactory.localDefault().appendixFollows());
        return Set.copyOf(walked);
    }

    private record Invocation(int exit, String out, String err) {
    }

    private Invocation cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, new RetrievalCliFacade(service),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Invocation(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private AgentNavigationResponse<RankedResult> mcp(String query, String tieBreak, boolean graphExpand) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", query);
        input.put("detailLevel", "full");
        input.put("graphExpand", graphExpand);
        if (tieBreak != null) {
            input.put("tieBreak", tieBreak);
        }
        return new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(input);
    }

    /**
     * The links from {@code sourceId} that the appendix walk crosses into a row of {@code page}, over {@link #WALKED}.
     */
    private List<Link> inScopeLinksIntoThePage(String sourceId, List<RankedResult> page) {
        List<String> pageIds = ids(page);
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .filter(l -> l.sourceId().equals(sourceId))
                .filter(l -> WALKED.contains(l.type()))
                .filter(l -> pageIds.contains(l.targetId()))
                .toList();
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static List<RankedResult> graphRows(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH).toList();
    }
}
