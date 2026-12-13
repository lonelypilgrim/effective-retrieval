package io.effective.retrieval.core.runtime.trace;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 249 (T010 / C11, C12b, D5, H-2) — registry-driven {@link EntrypointTraceReadModel}: a single-link
 * kind resolves its handler; a two-link (web) chain resolves over two hops with the existing MIN(targetId)
 * tie-break; a SELF (empty chain) kind resolves the handler to the entrypoint ITSELF (non-empty forward
 * flow, NOT {@code entrypoint.unresolved_handler}) with the self-hop's EXACT fields asserted; a kind NOT in
 * the registry is not enumerated; a non-empty chain with a missing hop link → null handler. Read-model-only
 * (allowed for the unit test — the full-service path is the GOLDEN's job).
 */
class EntrypointTraceReadModelRegistryTest {

    private static final String GEN = "gen-1";

    private static EntrypointKindRegistry registry() {
        return EntrypointKindRegistry.build(List.of(declaring(
                new EntrypointKindDeclaration("spring.endpoint", List.of("spring.endpoint.handled_by")),
                new EntrypointKindDeclaration("web.mapping", List.of("web.routes_to", "web.handled_by")),
                // Post-impl H1: entrypoint.annotated now resolves via the single-hop handled_by chain.
                new EntrypointKindDeclaration("entrypoint.annotated",
                        List.of("entrypoint.annotated.handled_by")),
                // Keep the generic SELF (empty-chain) core capability exercised via a synthetic kind, since
                // entrypoint.annotated is no longer SELF.
                new EntrypointKindDeclaration("synthetic.self", List.of()))));
    }

    private static RetrievalPlugin declaring(EntrypointKindDeclaration... declarations) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("decl", "0.1.0", List.of(), List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<EntrypointKindDeclaration> entrypointKinds() {
                return List.of(declarations);
            }
        };
    }

    private static Artifact art(String id, String kind, String name, String sourcePath, int line,
                                Confidence confidence, String producer, Map<String, Object> fields) {
        Evidence evidence = new Evidence(producer, sourcePath, line, line + 2, name, "fixture", confidence);
        return new Artifact(id, kind, "root", name, name, "summary " + name, "search " + name,
                sourcePath + ":L" + line, fields, producer, GEN, List.of(evidence));
    }

    private static Link link(String src, String tgt, String type) {
        Evidence e = new Evidence("p", "src/l.txt", 1, 1, type, "fixture " + type, Confidence.EXACT);
        return new Link(src + "|" + type + "|" + tgt, src, tgt, type, Confidence.EXACT, "fixture " + type,
                Map.of(), "p", GEN, List.of(e));
    }

    private static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    private EntrypointTraceReadModel readModel(GraphSnapshot snapshot, FlowRunner flowRunner) {
        return new EntrypointTraceReadModel(snapshot, snapshot::artifact, flowRunner,
                id -> emptyCoverage(), GEN, GenerationFreshnessState.CURRENT, registry());
    }

    private static TestCoverageView emptyCoverage() {
        return new TestCoverageView(TestCoverageView.STATUS_NOT_INDEXED, "subject", "java.method",
                TestCoverageView.DIRECTION_COVERED_BY, List.of(), null, false, 0, null);
    }

    @Test
    void singleLinkKindResolvesItsHandler() {
        GraphSnapshot snapshot = snapshot(
                List.of(art("spring.endpoint:E", "spring.endpoint", "GET /e",
                                "src/main/java/E.java", 10, Confidence.EXACT, "spring-mvc",
                                Map.of("urlPatterns", List.of("/e"))),
                        art("java.method:E.handle", "java.method", "handle",
                                "src/main/java/E.java", 11, Confidence.EXACT, "java-source", Map.of())),
                List.of(link("spring.endpoint:E", "java.method:E.handle", "spring.endpoint.handled_by")));

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/e", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNotNull();
        assertThat(c.handler().artifactId()).isEqualTo("java.method:E.handle");
        assertThat(c.handler().linkType()).isEqualTo("spring.endpoint.handled_by");
    }

    @Test
    void twoLinkChainResolvesOverTwoHopsWithMinTargetIdTieBreak() {
        GraphSnapshot snapshot = snapshot(
                List.of(art("web.mapping:m", "web.mapping", "/m/*", "WEB-INF/web.xml", 5,
                                Confidence.EXACT, "web-xml", Map.of("urlPatterns", List.of("/m/*"))),
                        art("web.servlet:S", "web.servlet", "S", "WEB-INF/web.xml", 3,
                                Confidence.EXACT, "web-xml", Map.of()),
                        art("java.class:AHandler", "java.class", "AHandler", "src/A.java", 2,
                                Confidence.EXACT, "java-source", Map.of()),
                        art("java.class:ZHandler", "java.class", "ZHandler", "src/Z.java", 2,
                                Confidence.EXACT, "java-source", Map.of())),
                List.of(link("web.mapping:m", "web.servlet:S", "web.routes_to"),
                        // Two web.handled_by from the servlet: MIN(targetId) (AHandler) wins the tie.
                        link("web.servlet:S", "java.class:ZHandler", "web.handled_by"),
                        link("web.servlet:S", "java.class:AHandler", "web.handled_by")));

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/m/x", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNotNull();
        assertThat(c.handler().artifactId()).isEqualTo("java.class:AHandler");
        assertThat(c.handler().linkType()).isEqualTo("web.handled_by");
    }

    @Test
    void selfKindResolvesToEntrypointWithExactSelfHopFieldsAndNonEmptyFlow() {
        // SELF (empty-chain) is a general core capability (H-2/C12b). entrypoint.annotated is no longer
        // SELF (post-impl H1), so this asserts SELF via a synthetic empty-chain kind to keep the capability
        // covered: the handler resolves to the entrypoint itself with the self-hop's EXACT fields.
        Artifact entry = art("synthetic.self:com.x.R#read()", "synthetic.self",
                "com.x.R#read", "src/main/java/com/x/R.java", 42, Confidence.INFERRED,
                "synthetic-producer", Map.of("architecturalRole", "role.entry"));
        GraphSnapshot snapshot = snapshot(List.of(entry), List.of());

        // The forward calls* walk from the entrypoint id yields one downstream hop (non-empty flow).
        FlowRunner flow = (handlerId, depth) -> new FlowExplanationResult(handlerId, GEN,
                GenerationFreshnessState.CURRENT, "1 step",
                List.of(new FlowStep(1, 1, handlerId, "java.method:com.x.Svc#run()", "java.method",
                        "run", "com.x.Svc#run", "role.service", "link-1", "calls", Confidence.EXACT,
                        "calls run", "java-source", GEN, "src/main/java/com/x/Svc.java:L9", List.of())),
                null, List.of());

        EntrypointTraceResult result = readModel(snapshot, flow)
                .compose("com.x.R#read", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNotNull();
        // The handler IS the entrypoint itself (SELF).
        assertThat(c.handler().artifactId()).isEqualTo("synthetic.self:com.x.R#read()");
        // EXACT self-hop fields (H-2/C12b).
        assertThat(c.handler().linkType()).isEqualTo("self");
        assertThat(c.handler().producer()).isEqualTo("synthetic-producer");
        assertThat(c.handler().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(c.handler().sourcePath()).isEqualTo("src/main/java/com/x/R.java");
        assertThat(c.handler().sourceLine()).isEqualTo(42);
        // Non-empty forward flow; NOT unresolved_handler.
        assertThat(result.downstreamCalls()).extracting(TraceHop::artifactId)
                .containsExactly("java.method:com.x.Svc#run()");
        assertThat(result.envelope().diagnostics()).extracting(d -> d.code())
                .doesNotContain("entrypoint.unresolved_handler", "entrypoint.no_match");
    }

    @Test
    void annotatedKindResolvesHandlerViaHandledByHopToTheUnderlyingMethod() {
        // Post-impl H1: entrypoint.annotated resolves its handler via the single-hop
        // entrypoint.annotated.handled_by bridge to the underlying java.method (where calls live).
        GraphSnapshot snapshot = snapshot(
                List.of(art("entrypoint.annotated:com.x.R#read()", "entrypoint.annotated",
                                "com.x.R#read", "src/main/java/com/x/R.java", 42, Confidence.INFERRED,
                                "annotation-entrypoint", Map.of("architecturalRole", "role.entry",
                                        "urlPatterns", List.of("/r"))),
                        art("java.method:com.x.R#read()", "java.method", "read",
                                "src/main/java/com/x/R.java", 42, Confidence.EXACT, "java-source", Map.of())),
                List.of(link("entrypoint.annotated:com.x.R#read()", "java.method:com.x.R#read()",
                        "entrypoint.annotated.handled_by")));

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/r", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNotNull();
        // The handler is the underlying java.method (NOT SELF), reached over the handled_by hop.
        assertThat(c.handler().artifactId()).isEqualTo("java.method:com.x.R#read()");
        assertThat(c.handler().linkType()).isEqualTo("entrypoint.annotated.handled_by");
        assertThat(result.envelope().diagnostics()).extracting(d -> d.code())
                .doesNotContain("entrypoint.unresolved_handler", "entrypoint.no_match");
    }

    @Test
    void kindNotInRegistryIsNotEnumeratedAsCandidate() {
        // struts.action is role.entry but NOT registered → not a trace_boundary_flow candidate.
        GraphSnapshot snapshot = snapshot(
                List.of(art("struts.action:doIt", "struts.action", "doIt", "src/S.java", 1,
                        Confidence.EXACT, "struts", Map.of("urlPatterns", List.of("/doIt")))),
                List.of());

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/doIt", null, 8, 20, null);

        assertThat(result.candidates()).isEmpty();
        assertThat(result.envelope().diagnostics()).extracting(d -> d.code())
                .contains("entrypoint.no_match");
    }

    @Test
    void nonEmptyChainWithMissingHopYieldsNullHandler() {
        // no web.routes_to link → first hop missing.
        GraphSnapshot snapshot = snapshot(
                List.of(art("web.mapping:orphan", "web.mapping", "/orphan/*", "WEB-INF/web.xml", 5,
                        Confidence.EXACT, "web-xml", Map.of("urlPatterns", List.of("/orphan/*")))),
                List.of());

        EntrypointTraceResult result = readModel(snapshot, (h, d) -> emptyFlow())
                .compose("/orphan/x", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNull();
        assertThat(c.unresolvedReason()).isNotBlank();
        assertThat(result.envelope().diagnostics()).extracting(d -> d.code())
                .contains("entrypoint.unresolved_handler");
    }

    // ----------------------------------------------------------------- Feature 262 (T025)

    @Test
    void serviceRouteTwoHopChainWalksRouteToServiceToJavaTerminal() {
        // The service_route kind's 2-hop chain [invokes_service, service.handled_by] walks
        // route → service (hop-1 singleton firstLink) → java (terminal). Mirrors the web.mapping 2-hop.
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(declaring(
                new EntrypointKindDeclaration("entrypoint.profile.service_route",
                        List.of("entrypoint.profile.service_route.invokes_service",
                                "entrypoint.profile.service.handled_by"), true),
                new EntrypointKindDeclaration("entrypoint.profile.service",
                        List.of("entrypoint.profile.service.handled_by"), true))));

        GraphSnapshot snapshot = snapshot(
                List.of(art("entrypoint.profile.service_route:controller.xml#/createFoo+get",
                                "entrypoint.profile.service_route", "/createFoo", "controller.xml", 11,
                                Confidence.INFERRED, "entrypoint-xml",
                                Map.of("urlPatterns", List.of("/createFoo"), "serviceName", "createFoo")),
                        art("entrypoint.profile.service:services.xml#createFoo",
                                "entrypoint.profile.service", "createFoo", "services.xml", 4,
                                Confidence.INFERRED, "entrypoint-xml", Map.of("engine", "java")),
                        art("java.method:com.x.Foo#create()", "java.method", "create",
                                "src/Foo.java", 9, Confidence.EXACT, "java-source", Map.of())),
                List.of(link("entrypoint.profile.service_route:controller.xml#/createFoo+get",
                                "entrypoint.profile.service:services.xml#createFoo",
                                "entrypoint.profile.service_route.invokes_service"),
                        link("entrypoint.profile.service:services.xml#createFoo",
                                "java.method:com.x.Foo#create()",
                                "entrypoint.profile.service.handled_by")));

        EntrypointTraceReadModel readModel = new EntrypointTraceReadModel(snapshot, snapshot::artifact,
                (h, d) -> emptyFlow(), id -> emptyCoverage(), GEN, GenerationFreshnessState.CURRENT,
                registry);
        EntrypointTraceResult result = readModel.compose("/createFoo", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.kind()).isEqualTo("entrypoint.profile.service_route");
        assertThat(c.handler()).isNotNull();
        // The terminal handler is the java.method, reached over the service's terminal link type.
        assertThat(c.handler().artifactId()).isEqualTo("java.method:com.x.Foo#create()");
        assertThat(c.handler().linkType()).isEqualTo("entrypoint.profile.service.handled_by");
        // Chain-order proof (hop-1): the walk passed THROUGH the service waypoint. If hop-1 mis-resolved,
        // hop-2 (firstLink on a different source) would find no terminal → handler null. So a non-null
        // java terminal reached over service.handled_by REQUIRES the intermediate service node; additionally
        // pin that the only invokes_service edge from the route targets exactly that service waypoint.
        List<String> waypoints = new java.util.ArrayList<>();
        for (Link l : snapshot.linksFrom("entrypoint.profile.service_route:controller.xml#/createFoo+get")) {
            if (l.type().equals("entrypoint.profile.service_route.invokes_service")) {
                waypoints.add(l.targetId());
            }
        }
        assertThat(waypoints).containsExactly("entrypoint.profile.service:services.xml#createFoo");
        assertThat(result.envelope().diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("entrypoint.unresolved_handler", "entrypoint.no_match");
    }

    @Test
    void serviceRouteDanglingServiceYieldsUnresolvedHandlerNotSilentEmpty() {
        // hop-1 (invokes_service) missing → the route resolves no handler → unresolved_handler (US3).
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(declaring(
                new EntrypointKindDeclaration("entrypoint.profile.service_route",
                        List.of("entrypoint.profile.service_route.invokes_service",
                                "entrypoint.profile.service.handled_by"), true))));
        GraphSnapshot snapshot = snapshot(
                List.of(art("entrypoint.profile.service_route:controller.xml#/dangling+get",
                        "entrypoint.profile.service_route", "/dangling", "controller.xml", 11,
                        Confidence.INFERRED, "entrypoint-xml",
                        Map.of("urlPatterns", List.of("/dangling"), "serviceName", "ghost"))),
                List.of());

        EntrypointTraceReadModel readModel = new EntrypointTraceReadModel(snapshot, snapshot::artifact,
                (h, d) -> emptyFlow(), id -> emptyCoverage(), GEN, GenerationFreshnessState.CURRENT,
                registry);
        EntrypointTraceResult result = readModel.compose("/dangling", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNull();
        assertThat(c.unresolvedReason()).isNotBlank();
        Diagnostic unresolved = result.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.severity().name()).isEqualTo("WARN");
        // Dangling route has no engine/declaredTarget → no typed-terminal keys (the route itself is reached).
        assertThat(unresolved.details()).doesNotContainKey("engine");
    }

    // ----------------------------------------------------------------- Feature 262 (T040)

    private static EntrypointKindRegistry registryWithService() {
        return EntrypointKindRegistry.build(List.of(declaring(
                new EntrypointKindDeclaration("entrypoint.profile.service",
                        List.of("entrypoint.profile.service.handled_by"), true),
                new EntrypointKindDeclaration("web.mapping",
                        List.of("web.routes_to", "web.handled_by")))));
    }

    private EntrypointTraceReadModel readModelWithService(GraphSnapshot snapshot) {
        return new EntrypointTraceReadModel(snapshot, snapshot::artifact, (h, d) -> emptyFlow(),
                id -> emptyCoverage(), GEN, GenerationFreshnessState.CURRENT, registryWithService());
    }

    @Test
    void nonJavaServiceTerminalUnresolvedHandlerCarriesEngineAndDeclaredTarget() {
        // A service entrypoint with engine=entity-auto + no handled_by link → unresolved_handler payload
        // MUST carry engine + declaredTarget (the typed terminal, FR-006).
        Artifact service = art("entrypoint.profile.service:services.xml#createFoo",
                "entrypoint.profile.service", "createFoo", "framework/services.xml", 4,
                Confidence.INFERRED, "entrypoint-xml",
                Map.of("urlPatterns", List.of("/createFoo"), "engine", "entity-auto",
                        "declaredTarget", "Foo"));
        GraphSnapshot snapshot = snapshot(List.of(service), List.of());

        EntrypointTraceResult result = readModelWithService(snapshot).compose("/createFoo", null, 8, 20, null);

        EntrypointCandidate c = result.candidates().get(0);
        assertThat(c.handler()).isNull();
        Diagnostic unresolved = result.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst()
                .orElseThrow(() -> new AssertionError("no unresolved_handler in "
                        + result.envelope().diagnostics().stream().map(Diagnostic::code).toList()));
        assertThat(unresolved.severity().name()).isEqualTo("WARN");
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
        assertThat(unresolved.affectedArtifactIds())
                .contains("entrypoint.profile.service:services.xml#createFoo");
    }

    @Test
    void groovyServiceTerminalCarriesEngineAndLocationDeclaredTarget() {
        Artifact service = art("entrypoint.profile.service:services.xml#runGroovy",
                "entrypoint.profile.service", "runGroovy", "framework/services.xml", 7,
                Confidence.INFERRED, "entrypoint-xml",
                Map.of("urlPatterns", List.of("/runGroovy"), "engine", "groovy",
                        "declaredTarget", "component://x/Foo.groovy"));
        GraphSnapshot snapshot = snapshot(List.of(service), List.of());

        EntrypointTraceResult result = readModelWithService(snapshot)
                .compose("/runGroovy", null, 8, 20, null);

        Diagnostic unresolved = result.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.severity().name()).isEqualTo("WARN");
        assertThat(unresolved.details()).containsEntry("engine", "groovy");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "component://x/Foo.groovy");
        assertThat(unresolved.affectedArtifactIds())
                .contains("entrypoint.profile.service:services.xml#runGroovy");
    }

    @Test
    void serviceRouteToNonJavaServiceAttributesTypedTerminalToTheServiceNotTheRoute() {
        // T042 (via-join): a route whose service is non-java (no terminal handled_by) → the unresolved_handler
        // carries engine+declaredTarget read from the SERVICE entrypoint reached via invokes_service (the
        // deepest reached node), attributed to the service id, NOT the route.
        EntrypointKindRegistry registry = EntrypointKindRegistry.build(List.of(declaring(
                new EntrypointKindDeclaration("entrypoint.profile.service_route",
                        List.of("entrypoint.profile.service_route.invokes_service",
                                "entrypoint.profile.service.handled_by"), true),
                new EntrypointKindDeclaration("entrypoint.profile.service",
                        List.of("entrypoint.profile.service.handled_by"), true))));
        String routeId = "entrypoint.profile.service_route:controller.xml#/createFoo+get";
        String serviceId = "entrypoint.profile.service:services.xml#createFoo";
        GraphSnapshot snapshot = snapshot(
                List.of(art(routeId, "entrypoint.profile.service_route", "/createFoo", "controller.xml", 11,
                                Confidence.INFERRED, "entrypoint-xml",
                                Map.of("urlPatterns", List.of("/createFoo"), "serviceName", "createFoo")),
                        art(serviceId, "entrypoint.profile.service", "createFoo", "services.xml", 4,
                                Confidence.INFERRED, "entrypoint-xml",
                                Map.of("engine", "entity-auto", "declaredTarget", "Foo"))),
                List.of(link(routeId, serviceId,
                        "entrypoint.profile.service_route.invokes_service")));

        EntrypointTraceReadModel readModel = new EntrypointTraceReadModel(snapshot, snapshot::artifact,
                (h, d) -> emptyFlow(), id -> emptyCoverage(), GEN, GenerationFreshnessState.CURRENT,
                registry);
        EntrypointTraceResult result = readModel.compose("/createFoo", null, 8, 20, null);

        Diagnostic unresolved = result.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).containsEntry("engine", "entity-auto");
        assertThat(unresolved.details()).containsEntry("declaredTarget", "Foo");
        // Attributed to the SERVICE entrypoint (reached via the join), not the route.
        assertThat(unresolved.details()).containsEntry("resolvedEntrypoint", serviceId);
    }

    @Test
    void existingKindUnresolvedHandlerHasNoEngineOrDeclaredTargetKeys() {
        // BYTE-IDENTICAL guard: an existing kind (web.mapping, no engine/declaredTarget artifact fields)
        // → the unresolved_handler payload carries NEITHER key (the additive enrichment is presence-guarded).
        Artifact mapping = art("web.mapping:orphan", "web.mapping", "/orphan/*", "WEB-INF/web.xml", 5,
                Confidence.EXACT, "web-xml", Map.of("urlPatterns", List.of("/orphan/*")));
        GraphSnapshot snapshot = snapshot(List.of(mapping), List.of());

        EntrypointTraceResult result = readModelWithService(snapshot)
                .compose("/orphan/x", null, 8, 20, null);

        Diagnostic unresolved = result.envelope().diagnostics().stream()
                .filter(d -> d.code().equals("entrypoint.unresolved_handler")).findFirst().orElseThrow();
        assertThat(unresolved.details()).doesNotContainKey("engine");
        assertThat(unresolved.details()).doesNotContainKey("declaredTarget");
    }

    private static FlowExplanationResult emptyFlow() {
        return new FlowExplanationResult("none", GEN, GenerationFreshnessState.CURRENT, "0 steps",
                List.of(), null, List.of());
    }
}
