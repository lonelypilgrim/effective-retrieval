package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 262 (T035/T042/T043/T051/T070, US1-US3) — end-to-end through the REAL IndexingCoordinator +
 * ServiceLoader plugins (JavaSource + entrypoint-xml) and the shared RetrievalRuntimeFactory service path.
 * The shared fixture (T070) declares a service-route rule + a service-definition rule and writes a
 * controller.xml (java-service, entity-auto-service, dangling routes) + a services.xml (java service →
 * indexed method, java service → UNINDEXED method, entity-auto service). Asserts: the java chain walks
 * route→service→java + downstream (US1); the service def is independently 1-hop traceable (US1#2);
 * get_architecture lists BOTH route + service as role.entry (US1#3); the non-java terminal carries
 * engine+declaredTarget via the join AND directly (US2); the java-unindexed terminal is unresolved at the
 * service hop (RC-005); the dangling route is unresolved, not silent (US3); FR-003a coexistence.
 */
class EntrypointServiceChainForwardRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String JAVA_ROUTE_ID =
            "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createBar+get";
    private static final String JAVA_SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#createBar";
    private static final String ENTITY_ROUTE_ID =
            "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createFoo+get";
    private static final String ENTITY_SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#createFoo";
    private static final String GHOST_SERVICE_ID =
            "entrypoint.profile.service:framework/services.xml#ghostJava";

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /** T070 — the shared fixture: java handler + services.xml + controller.xml + profile rules. */
    private void writeSharedFixture() throws Exception {
        write("src/main/java/com/x/BarService.java",
                "package com.x;\n"
                        + "public class BarService {\n"
                        + "  private final Repo repo = new Repo();\n"
                        + "  public String create() { return repo.save(); }\n"
                        + "}\n");
        write("src/main/java/com/x/Repo.java",
                "package com.x;\n"
                        + "public class Repo { public String save() { return \"ok\"; } }\n");
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createBar\" engine=\"java\" "
                        + "location=\"com.x.BarService\" invoke=\"create\"/>\n"
                        + "  <service name=\"createFoo\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Foo\"/>\n"
                        + "  <service name=\"ghostJava\" engine=\"java\" "
                        + "location=\"com.x.NotIndexed\" invoke=\"run\"/>\n"
                        + "</services>\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/createBar\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createBar\"/>\n"
                        + "  </request-map>\n"
                        + "  <request-map uri=\"/createFoo\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createFoo\"/>\n"
                        + "  </request-map>\n"
                        + "  <request-map uri=\"/dangling\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"missingService\"/>\n"
                        + "  </request-map>\n"
                        + "  <request-map uri=\"/ghost\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"ghostJava\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service_route\n"
                        + "        name: ofbiz.controller.service\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        join:\n"
                        + "          childElement: event\n"
                        + "          where: { type: [service, service-multi] }\n"
                        + "          nameAttribute: invoke\n"
                        + "          targetKind: entrypoint.profile.service\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        name: ofbiz.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [default-entity-name, location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n");
    }

    private RetrievalService indexAndServe() {
        List<RetrievalPlugin> plugins =
                List.of(new JavaSourceRetrievalPlugin(), new EntrypointXmlRetrievalPlugin());
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        return RetrievalRuntimeFactory.withPlugins(plugins).create(projectRoot);
    }

    private static EntrypointCandidate candidateById(EntrypointTraceResult trace, String id) {
        return trace.candidates().stream().filter(c -> c.artifactId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no candidate " + id + " in "
                        + trace.candidates().stream().map(EntrypointCandidate::artifactId).toList()));
    }

    /** The target ids of links of {@code type} from {@code sourceId} (linksFrom is an Iterable). */
    private static List<String> linkTargets(GraphSnapshot snapshot, String sourceId, String type) {
        List<String> targets = new java.util.ArrayList<>();
        for (io.effective.retrieval.core.api.model.Link l : snapshot.linksFrom(sourceId)) {
            if (l.type().equals(type)) {
                targets.add(l.targetId());
            }
        }
        return targets;
    }

    // ---------------------------------------------------------------- US1: the java 2-hop chain (T035)

    @Test
    void javaServiceRouteWalksRouteToServiceToJavaWithDownstream() throws Exception {
        writeSharedFixture();
        RetrievalService service = indexAndServe();

        EntrypointTraceResult trace = service.traceFromEntrypoint("/createBar", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate route = candidateById(trace, JAVA_ROUTE_ID);
        assertThat(route.kind()).isEqualTo("entrypoint.profile.service_route");
        assertThat(route.handler()).isNotNull();
        // The terminal handler is the java.method reached over the service's terminal link.
        assertThat(route.handler().artifactId()).isEqualTo("java.method:com.x.BarService#create()");
        assertThat(route.handler().linkType()).isEqualTo("entrypoint.profile.service.handled_by");
        // ≥1 downstream hop reached via a `calls` edge — the exact repo save call (NOT a silent empty).
        assertThat(trace.downstreamCalls()).extracting(TraceHop::artifactId)
                .contains("java.method:com.x.Repo#save()");
        assertThat(trace.downstreamCalls()).filteredOn(h ->
                h.artifactId().equals("java.method:com.x.Repo#save()"))
                .singleElement().satisfies(h -> assertThat(h.linkType()).isEqualTo("calls"));
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler");
    }

    @Test
    void joinLinkIsMintedRouteToServiceAndIsOneToOne() throws Exception {
        writeSharedFixture();
        indexAndServe();

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // Exactly one invokes_service link from the java route, to the java service entrypoint (1:1).
        assertThat(linkTargets(snapshot, JAVA_ROUTE_ID,
                "entrypoint.profile.service_route.invokes_service")).containsExactly(JAVA_SERVICE_ID);
        // The dangling route mints NO invokes_service link (non-dangling guard, US3).
        assertThat(linkTargets(snapshot,
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/dangling+get",
                "entrypoint.profile.service_route.invokes_service")).isEmpty();
    }

    @Test
    void serviceDefIsIndependentlyTraceableOneHop() throws Exception {
        // US1 #2: the java service def is a standalone entrypoint (1-hop), not only a waypoint.
        writeSharedFixture();
        RetrievalService service = indexAndServe();

        EntrypointTraceResult trace = service.traceFromEntrypoint("createBar", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate svc = candidateById(trace, JAVA_SERVICE_ID);
        assertThat(svc.kind()).isEqualTo("entrypoint.profile.service");
        assertThat(svc.handler()).isNotNull();
        assertThat(svc.handler().artifactId()).isEqualTo("java.method:com.x.BarService#create()");
        assertThat(svc.handler().linkType()).isEqualTo("entrypoint.profile.service.handled_by");
    }

    @Test
    void getArchitectureListsBothRouteAndServiceAsRoleEntry() throws Exception {
        // US1 #3 / plan-gate finding 4: BOTH the route and the service are role.entry anchors.
        writeSharedFixture();
        RetrievalService service = indexAndServe();

        ArchitectureOverview architecture = service.getArchitecture();
        List<String> anchorIds = architecture.entrypoints().anchors().stream()
                .map(ArchitectureOverview.ArchitectureAnchor::id).toList();
        assertThat(anchorIds).contains(JAVA_ROUTE_ID, JAVA_SERVICE_ID);
        architecture.entrypoints().anchors().stream()
                .filter(a -> a.id().equals(JAVA_ROUTE_ID) || a.id().equals(JAVA_SERVICE_ID))
                .forEach(a -> assertThat(a.role()).isEqualTo("role.entry"));
    }

    // ---------------------------------------------------------------- US2: non-java typed terminal (T042)

    @Test
    void entityAutoServiceRouteReachesServiceWithTypedUnresolvedTerminal() throws Exception {
        writeSharedFixture();
        RetrievalService service = indexAndServe();

        // The route reaches the service entrypoint (URL->service fact) but the terminal is the typed
        // unresolved_handler carrying engine=entity-auto + declaredTarget=Foo.
        EntrypointTraceResult trace = service.traceFromEntrypoint("/createFoo", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate route = candidateById(trace, ENTITY_ROUTE_ID);
        assertThat(route.handler()).isNull();
        Diagnostic unresolved = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
        // The join link to the service entrypoint exists (the URL->service fact is visible).
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(linkTargets(snapshot, ENTITY_ROUTE_ID,
                "entrypoint.profile.service_route.invokes_service")).containsExactly(ENTITY_SERVICE_ID);
    }

    @Test
    void directTraceOnNonJavaServiceCarriesSameTypedTerminal() throws Exception {
        // US2 #3: a direct trace on the non-java service entrypoint carries the same typed terminal.
        writeSharedFixture();
        RetrievalService service = indexAndServe();

        EntrypointTraceResult trace = service.traceFromEntrypoint("createFoo", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate svc = candidateById(trace, ENTITY_SERVICE_ID);
        assertThat(svc.handler()).isNull();
        Diagnostic unresolved = trace.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
    }

    // ----------------------------------------------- US2/RC-005: java engine, unindexed method (T043)

    @Test
    void javaServiceWithUnindexedMethodIsUnresolvedAtServiceHopDirectlyAndViaRoute() throws Exception {
        writeSharedFixture();
        RetrievalService service = indexAndServe();

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        // No terminal handled_by from the ghost service (engine=java but location#invoke not indexed).
        assertThat(linkTargets(snapshot, GHOST_SERVICE_ID,
                "entrypoint.profile.service.handled_by")).isEmpty();

        // Directly on the service (1-hop): unresolved_handler.
        EntrypointTraceResult direct = service.traceFromEntrypoint("ghostJava", null,
                RetrievalControls.defaults(), null);
        EntrypointCandidate svc = candidateById(direct, GHOST_SERVICE_ID);
        assertThat(svc.handler()).isNull();
        assertThat(direct.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.unresolved_handler");

        // Via the route (2-hop): the route reaches the service but finds no terminal → unresolved_handler.
        EntrypointTraceResult viaRoute = service.traceFromEntrypoint("/ghost", null,
                RetrievalControls.defaults(), null);
        EntrypointCandidate route = candidateById(viaRoute,
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/ghost+get");
        assertThat(route.handler()).isNull();
        assertThat(viaRoute.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.unresolved_handler");
    }

    // ---------------------------------------------------------------- US3: dangling join honesty (T051)

    @Test
    void danglingServiceNameRouteIsUnresolvedNotSilentEmpty() throws Exception {
        writeSharedFixture();
        RetrievalService service = indexAndServe();

        EntrypointTraceResult trace = service.traceFromEntrypoint("/dangling", null,
                RetrievalControls.defaults(), null);

        EntrypointCandidate route = candidateById(trace,
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/dangling+get");
        assertThat(route.handler()).isNull();
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .contains("entrypoint.unresolved_handler");
    }

    // -------------------------------------------------- service artifact engine/declaredTarget fields

    @Test
    void serviceEntrypointArtifactCarriesEngineAndDeclaredTargetFields() throws Exception {
        writeSharedFixture();
        indexAndServe();

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        Optional<Artifact> entity = snapshot.artifact(ENTITY_SERVICE_ID);
        assertThat(entity).isPresent();
        assertThat(entity.get().fields().get("engine")).isEqualTo("entity-auto");
        assertThat(entity.get().fields().get("declaredTarget")).isEqualTo("Foo");
        assertThat(entity.get().fields()).doesNotContainKey("handlerType");

        Optional<Artifact> java = snapshot.artifact(JAVA_SERVICE_ID);
        assertThat(java).isPresent();
        assertThat(java.get().fields().get("engine")).isEqualTo("java");
        assertThat(java.get().fields().get("handlerType")).isEqualTo("com.x.BarService");
    }

    // ---------------------------------------------------------------- FR-003a coexistence (no collision)

    /**
     * FR-003a — a SINGLE controller.xml carrying BOTH a 261 direct-Java event ({@code type="java"} with the
     * FQCN on {@code path}) AND a service event ({@code type="service"} with the service name on
     * {@code invoke}), with BOTH the 261 direct-java route rule (default kind {@code entrypoint.profile}) and
     * the 262 service-route rule ({@code entrypoint.profile.service_route}) declared in one profile, yields
     * BOTH routes as DISTINCT kinds with DISTINCT ids and NO overwrite/collision: the java request-map mints
     * an {@code entrypoint.profile} artifact (id prefix {@code entrypoint.profile:}) whose terminal
     * {@code entrypoint.profile.handled_by} reaches the java.method (byte-identical to 261); the service
     * request-map mints an {@code entrypoint.profile.service_route} artifact (id prefix
     * {@code entrypoint.profile.service_route:}) whose {@code entrypoint.profile.service_route.invokes_service}
     * join reaches the service entrypoint.
     */
    private void writeCoexistenceFixture() throws Exception {
        write("src/main/java/com/x/DirectHandler.java",
                "package com.x;\n"
                        + "public class DirectHandler { public String list() { return \"direct\"; } }\n");
        write("src/main/java/com/x/BarService.java",
                "package com.x;\n"
                        + "public class BarService { public String create() { return \"ok\"; } }\n");
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createBar\" engine=\"java\" "
                        + "location=\"com.x.BarService\" invoke=\"create\"/>\n"
                        + "</services>\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/direct\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.x.DirectHandler\" invoke=\"list\"/>\n"
                        + "  </request-map>\n"
                        + "  <request-map uri=\"/createBar\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createBar\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        // BOTH the 261 direct-java route rule (default kind entrypoint.profile) AND the 262 service-route
        // rule (entrypoint.profile.service_route) + the service-definition rule, all over one controller.xml.
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - name: ofbiz.controller\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        handler:\n"
                        + "          childElement: event\n"
                        + "          where: { type: java }\n"
                        + "          classAttribute: path\n"
                        + "          methodAttribute: invoke\n"
                        + "      - kind: entrypoint.profile.service_route\n"
                        + "        name: ofbiz.controller.service\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        join:\n"
                        + "          childElement: event\n"
                        + "          where: { type: [service, service-multi] }\n"
                        + "          nameAttribute: invoke\n"
                        + "          targetKind: entrypoint.profile.service\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        name: ofbiz.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [default-entity-name, location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n");
    }

    @Test
    void directJavaAndServiceRoutesCoexistInOneControllerWithDistinctKindsNoCollision() throws Exception {
        writeCoexistenceFixture();
        indexAndServe();

        String directRouteId = "entrypoint.profile:webapp/WEB-INF/controller.xml#/direct+get";
        String serviceRouteId =
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createBar+get";
        String serviceId = "entrypoint.profile.service:framework/services.xml#createBar";

        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // BOTH artifacts exist, with DISTINCT ids and DISTINCT kinds (no overwrite/collision).
        Optional<Artifact> directRoute = snapshot.artifact(directRouteId);
        Optional<Artifact> serviceRoute = snapshot.artifact(serviceRouteId);
        assertThat(directRoute).isPresent();
        assertThat(serviceRoute).isPresent();
        assertThat(directRouteId).isNotEqualTo(serviceRouteId);
        assertThat(directRoute.get().kind()).isEqualTo("entrypoint.profile");
        assertThat(directRoute.get().id()).startsWith("entrypoint.profile:");
        assertThat(serviceRoute.get().kind()).isEqualTo("entrypoint.profile.service_route");
        assertThat(serviceRoute.get().id()).startsWith("entrypoint.profile.service_route:");

        // FR-003a gate: NO cross-kind artifact. The java request-map (/direct) mints NO service_route (it has
        // no service child); the service request-map (/createBar) mints NO direct entrypoint.profile (it has
        // no java child). The route artifact MINT is gated on the child event-type, not just the LINK.
        assertThat(snapshot.artifact(
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/direct+get")).isEmpty();
        assertThat(snapshot.artifact(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/createBar+get")).isEmpty();

        // The 261 direct-java route still mints entrypoint.profile.handled_by to its java.method
        // (byte-identical 261 behavior) — and NOT the service-route join link type.
        assertThat(linkTargets(snapshot, directRouteId, "entrypoint.profile.handled_by"))
                .containsExactly("java.method:com.x.DirectHandler#list()");
        assertThat(linkTargets(snapshot, directRouteId,
                "entrypoint.profile.service_route.invokes_service")).isEmpty();

        // The 262 service route mints the invokes_service join to the service entrypoint — and NOT the
        // 261 direct-java handled_by link type.
        assertThat(linkTargets(snapshot, serviceRouteId,
                "entrypoint.profile.service_route.invokes_service")).containsExactly(serviceId);
        assertThat(linkTargets(snapshot, serviceRouteId, "entrypoint.profile.handled_by")).isEmpty();

        // The service route reaches java via its OWN terminal (entrypoint.profile.service.handled_by),
        // distinct from the 261 direct route's terminal link type.
        assertThat(linkTargets(snapshot, serviceId, "entrypoint.profile.service.handled_by"))
                .containsExactly("java.method:com.x.BarService#create()");
    }

    // ---------------------------------------------------------------- RC-005: service-multi e2e (FR-003)

    /**
     * RC-005 / SC-005 — a {@code type="service-multi"} routing event is selected by the same service-route
     * rule (the list-valued {@code where.type=[service, service-multi]}) and carries the invoked name on the
     * same {@code invoke} attribute. This is the END-TO-END assertion (through the real IndexingCoordinator +
     * the trace read model): the service-multi route mints the {@code invokes_service} join AND forward
     * {@code trace_boundary_flow} walks route → service → java.method, identical to the {@code type="service"}
     * shape. (The unit-level join is covered by EntrypointXmlInvokesServiceLinkExtractorTest; this adds the
     * missing e2e forward-trace assertion.)
     */
    @Test
    void serviceMultiRouteMintsJoinAndForwardTracesToJava() throws Exception {
        write("src/main/java/com/x/BarService.java",
                "package com.x;\npublic class BarService { public String create() { return \"ok\"; } }\n");
        write("framework/services.xml",
                "<services>\n  <service name=\"createBar\" engine=\"java\" "
                        + "location=\"com.x.BarService\" invoke=\"create\"/>\n</services>\n");
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/createBar\" method=\"get\">\n"
                        + "    <event type=\"service-multi\" invoke=\"createBar\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("retrieval-profile.yml",
                "pluginSettings:\n"
                        + "  entrypoint-xml:\n"
                        + "    rules:\n"
                        + "      - kind: entrypoint.profile.service_route\n"
                        + "        name: ofbiz.controller.service\n"
                        + "        files: [\"**/WEB-INF/controller.xml\"]\n"
                        + "        element: request-map\n"
                        + "        idAttributes: [uri, method]\n"
                        + "        urlAttribute: uri\n"
                        + "        join:\n"
                        + "          childElement: event\n"
                        + "          where: { type: [service, service-multi] }\n"
                        + "          nameAttribute: invoke\n"
                        + "          targetKind: entrypoint.profile.service\n"
                        + "      - kind: entrypoint.profile.service\n"
                        + "        name: ofbiz.service\n"
                        + "        files: [\"**/services.xml\"]\n"
                        + "        element: service\n"
                        + "        idAttributes: [name]\n"
                        + "        engineAttribute: engine\n"
                        + "        declaredTargetAttributes: [default-entity-name, location]\n"
                        + "        handler:\n"
                        + "          where: { engine: java }\n"
                        + "          classAttribute: location\n"
                        + "          methodAttribute: invoke\n");
        RetrievalService service = indexAndServe();

        // The join link is minted (URL->service fact visible) for the service-multi event shape.
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        assertThat(linkTargets(snapshot, JAVA_ROUTE_ID,
                "entrypoint.profile.service_route.invokes_service")).containsExactly(JAVA_SERVICE_ID);

        // Forward trace walks route -> service -> java.method (the 2-hop chain), not a silent empty.
        EntrypointTraceResult trace = service.traceFromEntrypoint("/createBar", null,
                RetrievalControls.defaults(), null);
        EntrypointCandidate route = candidateById(trace, JAVA_ROUTE_ID);
        assertThat(route.kind()).isEqualTo("entrypoint.profile.service_route");
        assertThat(route.handler()).isNotNull();
        assertThat(route.handler().artifactId()).isEqualTo("java.method:com.x.BarService#create()");
        assertThat(route.handler().linkType()).isEqualTo("entrypoint.profile.service.handled_by");
        assertThat(trace.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.no_match", "entrypoint.unresolved_handler");
    }
}
