package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 527 (T006): over a real tree indexed by the shipped plugin set, a search that seeds a JAX-RS handler method,
 * a web.xml servlet or filter, or a scheduled method (or class) serves the entry that the handler link names as a GRAPH
 * row, on MCP and CLI alike. Each query shares no token with the entry it reaches, so the entry is not lexical (asserted
 * per query), and no seed has a frozen-scope neighbour, so the GRAPH rows are exactly the handler entries. Synthetic
 * {@code com.acme} only.
 */
class HandlerAppendixOtherPluginsServedFixtureTest {

    static final String LOOKUP = "java.method:com.acme.orders.OrderResource#lookup(String)";
    static final String LOOKUP_ENDPOINT = "jaxrs.endpoint:com.acme.orders.OrderResource#lookup(String)";
    static final String ORDER_RESOURCE = "java.class:com.acme.orders.OrderResource";
    static final String TRACK = "java.method:com.acme.shipping.ShipmentApi#track(String)";
    static final String TRACK_ENDPOINT = "jaxrs.endpoint:com.acme.shipping.ShipmentApi#track(String)";
    static final String CASHBOX = "web.servlet:src/main/webapp/WEB-INF/web.xml#posEndpoint";
    static final String TURNSTILE = "web.filter:src/main/webapp/WEB-INF/web.xml#entryGuard";
    static final String PURGE = "java.method:com.acme.jobs.Housekeeper#purge()";
    static final String SWEEP = "java.method:com.acme.jobs.SweepJob#execute(JobExecutionContext)";
    static final String SWEEP_JOB = "scheduling.quartz_job:com.acme.jobs.SweepJob";
    static final String ROLLUP = "java.class:com.acme.jobs.NightlyRollup";
    static final String ROLLUP_JOB = "scheduling.quartz_job:com.acme.jobs.NightlyRollup";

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
        // JAX-RS: a class-declared resource (EXACT) whose method returns Invoice, and an interface-declared one
        // (INFERRED) whose method returns Parcel. The endpoint's text carries its id (signature with parameter
        // types), URL, verb, declaring type and method name, never the return type.
        write("src/main/java/com/acme/orders/Invoice.java", "package com.acme.orders;\npublic class Invoice {\n}\n");
        write("src/main/java/com/acme/orders/Plinth.java",
                "package com.acme.orders;\npublic abstract class Plinth {\n}\n");
        write("src/main/java/com/acme/orders/OrderResource.java", """
                package com.acme.orders;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;
                import jakarta.ws.rs.PathParam;

                @Path("/orders")
                public class OrderResource extends Plinth {
                    @GET
                    @Path("/{id}")
                    public Invoice lookup(@PathParam("id") String id) {
                        return null;
                    }
                }
                """);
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
        // web.xml: the servlet and filter classes are not in the tree, so no web.handled_by link exists and each
        // declaration is found by its class name alone; the mappings carry only names and URL patterns.
        write("src/main/webapp/WEB-INF/web.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <web-app xmlns="http://xmlns.jcp.org/xml/ns/javaee" version="4.0">
                  <servlet>
                    <servlet-name>posEndpoint</servlet-name>
                    <servlet-class>com.acme.web.Cashbox</servlet-class>
                  </servlet>
                  <servlet-mapping>
                    <servlet-name>posEndpoint</servlet-name>
                    <url-pattern>/checkout/*</url-pattern>
                  </servlet-mapping>
                  <servlet-mapping>
                    <servlet-name>posEndpoint</servlet-name>
                    <url-pattern>/register/*</url-pattern>
                  </servlet-mapping>
                  <filter>
                    <filter-name>entryGuard</filter-name>
                    <filter-class>com.acme.web.Turnstile</filter-class>
                  </filter>
                  <filter-mapping>
                    <filter-name>entryGuard</filter-name>
                    <url-pattern>/admin/*</url-pattern>
                  </filter-mapping>
                </web-app>
                """);
        // Scheduling: a @Scheduled method returning Tally, a Quartz job declaring execute (it throws Backlog), and a
        // QuartzJobBean subclass declaring only executeInternal, whose runs link targets its class (INFERRED).
        write("src/main/java/com/acme/jobs/Tally.java", "package com.acme.jobs;\npublic class Tally {\n}\n");
        write("src/main/java/com/acme/jobs/Backlog.java",
                "package com.acme.jobs;\npublic class Backlog extends Exception {\n}\n");
        write("src/main/java/com/acme/jobs/Auditable.java", "package com.acme.jobs;\npublic interface Auditable {\n}\n");
        write("src/main/java/com/acme/jobs/Housekeeper.java", """
                package com.acme.jobs;

                import org.springframework.scheduling.annotation.Scheduled;

                public class Housekeeper {
                    @Scheduled(cron = "0 0 3 * * *")
                    public Tally purge() {
                        return null;
                    }
                }
                """);
        write("src/main/java/com/acme/jobs/SweepJob.java", """
                package com.acme.jobs;

                import org.quartz.Job;
                import org.quartz.JobExecutionContext;

                public class SweepJob implements Job {
                    @Override
                    public void execute(JobExecutionContext context) throws Backlog {
                    }
                }
                """);
        write("src/main/java/com/acme/jobs/NightlyRollup.java", """
                package com.acme.jobs;

                import org.quartz.JobExecutionContext;
                import org.springframework.scheduling.quartz.QuartzJobBean;

                public class NightlyRollup extends QuartzJobBean implements Auditable {
                    @Override
                    protected void executeInternal(JobExecutionContext context) {
                    }
                }
                """);
        service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        Invocation index = cli("index", projectRoot.toString(), "--format", "json");
        assertThat(index.exit()).as(index.err()).isZero();
        snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot));
    }

    private List<Link> links(String type) {
        return StreamSupport.stream(snapshot.linksUnboundedScan().spliterator(), false)
                .filter(l -> l.type().equals(type)).toList();
    }

    /** The one source of a {@code type} link into {@code targetId}. */
    private String soleSourceInto(String type, String targetId) {
        List<String> sources = links(type).stream().filter(l -> l.targetId().equals(targetId))
                .map(Link::sourceId).toList();
        assertThat(sources).as(type + " into " + targetId).hasSize(1);
        return sources.getFirst();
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

    private AgentNavigationResponse<RankedResult> mcp(String query, boolean graphExpand) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", query);
        input.put("detailLevel", "full");
        input.put("graphExpand", graphExpand);
        return new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(input);
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static List<RankedResult> graphRows(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() == MatchPhase.GRAPH).toList();
    }

    private static List<RankedResult> lexicalRows(List<RankedResult> rows) {
        return rows.stream().filter(r -> r.matchPhase() != MatchPhase.GRAPH).toList();
    }

    private static String reached(String seed, String linkType, String confidence) {
        return "graph-expanded from " + seed + " via " + linkType + " (" + confidence + ")";
    }

    /**
     * With the appendix on, the lexical rows are the {@code graphExpand=false} page as a sequence, and the GRAPH rows
     * are exactly {@code expected} (entry id to rationale), in that order. Preconditions: every seed is lexical and no
     * entry is.
     */
    private void assertServed(String query, List<String> seeds, Map<String, String> expected) {
        List<RankedResult> off = mcp(query, false).data();
        List<RankedResult> on = mcp(query, true).data();

        assertThat(ids(off)).as("precondition: the seeds are lexical").containsAll(seeds);
        assertThat(ids(off)).as("precondition: no entry is lexical").doesNotContainAnyElementsOf(expected.keySet());
        assertThat(graphRows(off)).as("graphExpand=false serves no GRAPH row").isEmpty();
        assertThat(ids(lexicalRows(on))).containsExactlyElementsOf(ids(off));
        Map<String, String> served = new LinkedHashMap<>();
        graphRows(on).forEach(row -> served.put(row.artifactId(), row.explanation()));
        assertThat(served).containsExactlyEntriesOf(expected);
    }

    private Link soleLink(String type, String sourceId) {
        List<Link> links = links(type).stream().filter(l -> l.sourceId().equals(sourceId)).toList();
        assertThat(links).as(type + " from " + sourceId).hasSize(1);
        return links.getFirst();
    }

    @Test
    void aClassDeclaredEndpointFollowsItsHandlerMethodsSearch() {
        // US1 AS1: the method is found by its return type; the endpoint text never carries it.
        assertServed("Invoice", List.of(LOOKUP), Map.of(LOOKUP_ENDPOINT,
                reached(LOOKUP, "jaxrs.endpoint.handled_by", "EXACT")));
    }

    @Test
    void anEndpointThatRanksLexicallyIsNotAppendedAgain() {
        // US1 AS2: the endpoint text carries the method name, so the endpoint is lexical beside its handler.
        List<RankedResult> on = mcp("lookup", true).data();

        assertThat(ids(lexicalRows(on))).contains(LOOKUP, LOOKUP_ENDPOINT);
        assertThat(ids(on)).filteredOn(LOOKUP_ENDPOINT::equals).hasSize(1);
        assertThat(ids(graphRows(on))).doesNotContain(LOOKUP_ENDPOINT);
    }

    @Test
    void graphExpandOffServesNoGraphRowForAnyFamily() {
        // US1 AS3, US2 AS3, US3 AS4.
        for (String query : List.of("Invoice", "Parcel", "Cashbox", "Turnstile", "Tally", "Backlog",
                "Auditable")) {
            assertThat(graphRows(mcp(query, false).data())).as(query).isEmpty();
        }
    }

    @Test
    void anInterfaceDeclaredEndpointFollowsItsInterfaceMethodAsInferred() {
        // US1 AS4, plan R8: the visited root of an interface-declared resource is the interface, so the endpoint and
        // its INFERRED link name the interface method (verified on the host at base before this test was written).
        Link link = soleLink("jaxrs.endpoint.handled_by", TRACK_ENDPOINT);
        assertThat(link.targetId()).isEqualTo(TRACK);
        assertThat(link.confidence().name()).isEqualTo("INFERRED");

        assertServed("Parcel", List.of(TRACK), Map.of(TRACK_ENDPOINT,
                reached(TRACK, "jaxrs.endpoint.handled_by", "INFERRED")));
    }

    @Test
    void aResourceClassSeedReachesNoEndpoint() {
        // US1 AS5: the link's target is the method; the one-hop appendix does not walk from a class to its members'
        // entries. The class is found by its superclass name, which neither the method nor the endpoint carries.
        List<RankedResult> on = mcp("Plinth", true).data();

        assertThat(ids(lexicalRows(on))).contains(ORDER_RESOURCE).doesNotContain(LOOKUP);
        assertThat(ids(on)).doesNotContain(LOOKUP_ENDPOINT);
    }

    @Test
    void aServletSeedServesItsTwoMappings() {
        // US2 AS1.
        String checkout = soleMappingTo(CASHBOX, "/checkout/*");
        String register = soleMappingTo(CASHBOX, "/register/*");

        assertServed("Cashbox", List.of(CASHBOX), orderedOf(
                checkout, reached(CASHBOX, "web.routes_to", "EXACT"),
                register, reached(CASHBOX, "web.routes_to", "EXACT")));
    }

    @Test
    void aFilterSeedServesItsMapping() {
        // US2 AS2.
        String admin = soleMappingTo(TURNSTILE, "/admin/*");

        assertServed("Turnstile", List.of(TURNSTILE), Map.of(admin, reached(TURNSTILE, "web.routes_to", "EXACT")));
    }

    @Test
    void aScheduledMethodSeedServesItsSchedule() {
        // US3 AS1: found by its return type.
        String schedule = soleSourceInto("scheduling.runs", PURGE);
        assertThat(schedule).startsWith("scheduling.scheduled_method:com.acme.jobs.Housekeeper#purge");

        assertServed("Tally", List.of(PURGE), Map.of(schedule, reached(PURGE, "scheduling.runs", "EXACT")));
    }

    @Test
    void aQuartzExecuteSeedServesItsJob() {
        // US3 AS2: found by the exception it throws.
        assertServed("Backlog", List.of(SWEEP), Map.of(SWEEP_JOB, reached(SWEEP, "scheduling.runs", "EXACT")));
    }

    @Test
    void aClassTargetedScheduleFollowsItsClassSeedAsInferred() {
        // US3 AS3: executeInternal is not the execute method the job names, so the runs link targets the class. The
        // class is found by the marker interface it implements, which the job's text (id, class, method) never carries.
        Link link = soleLink("scheduling.runs", ROLLUP_JOB);
        assertThat(link.targetId()).isEqualTo(ROLLUP);
        assertThat(link.confidence().name()).isEqualTo("INFERRED");

        assertServed("Auditable", List.of(ROLLUP), Map.of(ROLLUP_JOB,
                reached(ROLLUP, "scheduling.runs", "INFERRED")));
    }

    @Test
    void cliAndMcpServeTheSameBytesWithTheAppendixAndWithout() {
        // RC-003, through 526's envelope comparison.
        String on = ResponseJson.toJson(SearchArtifactsTool.toPayload(mcp("Invoice", true), DetailLevel.FULL));
        String off = ResponseJson.toJson(SearchArtifactsTool.toPayload(mcp("Invoice", false), DetailLevel.FULL));

        Invocation cliOn = cli("search", "Invoice", "--detailLevel", "full", "--format", "json");
        Invocation cliOff = cli("search", "Invoice", "--detailLevel", "full", "--format", "json",
                "--no-graph-expand");

        assertThat(cliOn.exit()).as(cliOn.err()).isZero();
        assertThat(cliOff.exit()).as(cliOff.err()).isZero();
        assertThat(cliOn.out().stripTrailing()).isEqualTo(on).contains(LOOKUP_ENDPOINT);
        assertThat(cliOff.out().stripTrailing()).isEqualTo(off).doesNotContain(LOOKUP_ENDPOINT);
    }

    /** The one {@code web.mapping} linked to {@code declaration} whose URL pattern is {@code urlPattern}. */
    private String soleMappingTo(String declaration, String urlPattern) {
        List<String> sources = links("web.routes_to").stream()
                .filter(l -> l.targetId().equals(declaration))
                .map(Link::sourceId)
                .filter(id -> snapshot.artifact(id)
                        .map(a -> urlPattern.equals(a.fields().get("urlPattern"))).orElse(false))
                .toList();
        assertThat(sources).as(urlPattern + " → " + declaration).hasSize(1);
        return sources.getFirst();
    }

    private static Map<String, String> orderedOf(String k1, String v1, String k2, String v2) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(k1, v1);
        map.put(k2, v2);
        return map;
    }
}
