package io.effective.retrieval.tests;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 367 — SC-006a (hard gate): the cross-plugin path is EXERCISED, not assumed.
 *
 * <p><b>Why an indexing IT rather than another in-memory fixture.</b> SC-006's synthetic-kind cell is
 * satisfiable entirely in memory by handing {@code SpringHttpInvokesLinkExtractor} a pre-built
 * {@code List<Artifact>}. The load-bearing assumption under User Story 1 is not "the predicate ignores
 * kind" — that is a source-level fact — but "{@code context.artifacts()} already holds a FOREIGN
 * plugin's artifacts when this extractor runs". Feature 344 never needed that and therefore never
 * exercised it. Only a real indexing run through the real plugin set can refute it, so both cells below
 * index a project and read the persisted graph.
 *
 * <p><b>{@code T-ss-1} (drives, the primary): the foreign producer is {@code entrypoint-xml}, and its
 * kind is INVENTED.</b> Three fixture facts were verified in source rather than assumed:
 * <ul>
 *   <li>the minted artifact's kind is the rule's free-form {@code kind} string, taken verbatim
 *       ({@code EntrypointXmlArtifactExtractor:115}; {@code EntrypointXmlConfig:103} parses it as a plain
 *       string and {@code EntrypointXmlRule:44-46} only trims and blank-defaults it) — so the YAML can
 *       supply a kind no allowlist could anticipate, which {@code jaxrs.endpoint} could not test;</li>
 *   <li>{@code urlPatterns} is the RAW value of the attribute named by {@code urlAttribute}
 *       ({@code :123-126} stores {@code List.of(match.urlValue())} unnormalised), so the XML attribute
 *       must hold {@code /api/ping} character for character — R-4 forgives nothing;</li>
 *   <li>the rule MUST declare a {@code handler} map with {@code classAttribute} and
 *       {@code methodAttribute}: a rule with neither {@code handler} nor {@code join} is skipped as
 *       {@code entrypoint-xml.malformed_settings} ({@code EntrypointXmlConfig:96-100}) and the fixture
 *       would silently mint nothing, turning a green into a fixture accident.</li>
 * </ul>
 *
 * <p><b>{@code T-jaxrs-1} (drives, secondary by design).</b> {@code jaxrs.endpoint} is precisely the
 * literal a two-kind allowlist would contain, so it cannot carry SC-006a on its own. It is here because
 * it is the row's motivating case and because it exercises a second, differently-shaped producer.
 *
 * <p>Both cells assert the EXACT target artifact id and the target's kind, never {@code count == 1}: a
 * stray {@code spring.endpoint} on {@code /api/ping} would false-green the whole foreign-producer claim.
 *
 * <p>No fixture path or file name contains the token {@code secret} (FR-020).
 */
class SpringHttpInvokesForeignProducerIT {

    /** A kind invented for this fixture — no allowlist could anticipate it (TQ-006). */
    private static final String PROBE_KIND = "acme.rendezvous.probe";
    private static final String PROBE_ROUTE_ID = PROBE_KIND + ":webapp/WEB-INF/routes.xml#/api/ping+get";
    private static final String JAXRS_ROUTE_ID = "jaxrs.endpoint:com.acme.res.PingResource#ping()";
    private static final String CLIENT_METHOD_ID = "java.method:com.acme.client.ProbeClient#call(String)";
    private static final String PING_PATH = "/api/ping";

    /**
     * T-ss-1 — SC-006a. The {@code urlPatterns}-carrying target is minted by
     * {@code retrieval-plugin-entrypoint-xml} under an invented kind, and the spring-beans rendezvous
     * reaches it across the plugin boundary with no dependency between the two modules.
     */
    @Test
    void tSs1_entrypointXmlRouteOfAnInventedKindIsReachedByTheSpringRendezvous(@TempDir Path project)
            throws Exception {
        writeProbeClient(project);
        write(project, "src/main/java/com/acme/probe/ProbeHandler.java", """
                package com.acme.probe;

                public class ProbeHandler {
                  public String ping() { return "pong"; }
                }
                """);
        write(project, "webapp/WEB-INF/routes.xml", """
                <site-conf xmlns="http://ofbiz.apache.org/Site-Conf">
                  <request-map uri="/api/ping" method="get">
                    <event type="java" path="com.acme.probe.ProbeHandler" invoke="ping"/>
                  </request-map>
                </site-conf>
                """);
        write(project, "retrieval-profile.yml", """
                pluginSettings:
                  entrypoint-xml:
                    rules:
                      - name: acme.routes
                        kind: acme.rendezvous.probe
                        files: ["**/WEB-INF/routes.xml"]
                        element: request-map
                        idAttributes: [uri, method]
                        urlAttribute: uri
                        handler:
                          childElement: event
                          where: { type: java }
                          classAttribute: path
                          methodAttribute: invoke
                """);

        GraphSnapshot snapshot = index(project);

        assertForeignTargetIsReallyThere(snapshot, PROBE_ROUTE_ID, PROBE_KIND);
        assertRendezvousReaches(snapshot, PROBE_ROUTE_ID);
    }

    /**
     * T-jaxrs-1 — D5 secondary. The same shape with the REAL JAX-RS plugin as the foreign producer.
     * Secondary, and labelled so: {@code jaxrs.endpoint} is a literal a two-kind allowlist contains, so a
     * green here is consistent with the defect the feature exists to remove. T-ss-1 is what excludes it.
     */
    @Test
    void tJaxrs1_realJaxrsRouteIsReachedByTheSpringRendezvous(@TempDir Path project) throws Exception {
        writeProbeClient(project);
        write(project, "src/main/java/com/acme/res/PingResource.java", """
                package com.acme.res;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;

                @Path("/api")
                public class PingResource {
                  @GET
                  @Path("/ping")
                  public String ping() { return "pong"; }
                }
                """);

        GraphSnapshot snapshot = index(project);

        assertForeignTargetIsReallyThere(snapshot, JAXRS_ROUTE_ID, "jaxrs.endpoint");
        assertRendezvousReaches(snapshot, JAXRS_ROUTE_ID);
    }

    // ===== harness =====

    /**
     * The fixture clamp: the foreign producer really ran, really minted the target under its own kind,
     * and really stored {@code /api/ping} character for character. Without it a red cell cannot be told
     * apart from a malformed rule or a path composition that produced something else, and T025 requires
     * exactly that distinction.
     */
    private static void assertForeignTargetIsReallyThere(GraphSnapshot snapshot, String targetId,
            String expectedKind) {
        Artifact target = snapshot.artifact(targetId)
                .orElseThrow(() -> new AssertionError("the foreign producer minted no " + targetId
                        + "; this is a FIXTURE fault, not evidence about the rendezvous"));
        assertThat(target.kind()).isEqualTo(expectedKind);
        assertThat(target.producer()).isNotEqualTo("spring-beans");
        assertThat(target.fields().get("urlPatterns")).isEqualTo(List.of(PING_PATH));
    }

    /**
     * The claim: exactly one {@code spring.http.invokes} link arrives at the foreign target, from the
     * client's enclosing {@code java.method}, at {@code INFERRED}, carrying the frozen two-key
     * {@code fields} map (FR-005).
     */
    private static void assertRendezvousReaches(GraphSnapshot snapshot, String targetId) {
        List<Link> rendezvous = java.util.stream.StreamSupport
                .stream(snapshot.linksTo(targetId).spliterator(), false)
                .filter(link -> "spring.http.invokes".equals(link.type()))
                .toList();

        assertThat(rendezvous).hasSize(1);
        Link link = rendezvous.get(0);
        assertThat(link.id()).isEqualTo(CLIENT_METHOD_ID + ":spring.http.invokes:" + targetId);
        assertThat(link.sourceId()).isEqualTo(CLIENT_METHOD_ID);
        assertThat(link.targetId()).isEqualTo(targetId);
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("spring-beans");
        // FR-005 as it survives PERSISTENCE, which is a different statement from the extractor-level
        // freeze T-widen-1 pins. RoleAssignmentService stamps `architecturalRole` onto EVERY indexed
        // record generically (RoleAssignmentService:315) — it predates this feature and is not a field
        // this extractor writes. The exact key set is asserted anyway rather than relaxed to
        // containsEntry: a target-kind key added to Link.fields by a future "fix" would land here.
        assertThat(link.fields())
                .containsOnlyKeys("architecturalRole", "clientPath", "matchedPattern")
                .containsEntry("clientPath", PING_PATH)
                .containsEntry("matchedPattern", PING_PATH);
    }

    /** Indexes through the REAL, ServiceLoader-discovered plugin set — the shipped configuration. */
    private static GraphSnapshot index(Path project) {
        RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()).index(project);
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(project));
    }

    private static void writeProbeClient(Path project) throws Exception {
        write(project, "src/main/java/com/acme/client/ProbeClient.java", """
                package com.acme.client;

                import org.springframework.web.client.RestTemplate;

                public class ProbeClient {

                  private static final String PING_PATH = "/api/ping";

                  private final RestTemplate restTemplate = new RestTemplate();

                  public String call(String base) {
                    return restTemplate.getForObject(base + PING_PATH, String.class);
                  }
                }
                """);
    }

    private static void write(Path project, String relativePath, String content) throws Exception {
        Path file = project.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
