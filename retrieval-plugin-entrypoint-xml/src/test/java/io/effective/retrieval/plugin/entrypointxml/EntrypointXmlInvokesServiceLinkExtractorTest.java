package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 262 (T024, US1, FR-003/FR-003b/FR-005, C11a) — the cross-DSL JOIN extractor: indexes service
 * entrypoints by their {@code name} field and mints exactly one
 * {@code entrypoint.profile.service_route.invokes_service} link per route (1:1), to the matching service
 * entrypoint, NOT a {@code calls} edge, with full evidence (producer/path/range/INFERRED/reason naming the
 * service). Non-dangling: an unindexed service name mints no link. A {@code service-multi} route joins
 * identically. Cross-file ambiguity (a name matching 2 service entrypoints in different files) → ONE join to
 * the lowest service id + an {@code entrypoint.profile.ambiguous_service} WARN naming both.
 */
class EntrypointXmlInvokesServiceLinkExtractorTest {

    private final EntrypointXmlInvokesServiceLinkExtractor extractor =
            new EntrypointXmlInvokesServiceLinkExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();

    private static Artifact serviceEntrypoint(String fileRel, String name) {
        String id = "entrypoint.profile.service:" + fileRel + "#" + name;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("engine", "java");
        Evidence ev = new Evidence("entrypoint-xml", fileRel, 4, 6, "", "matched service",
                Confidence.INFERRED);
        // The service entrypoint's NAME field is the join key (matched by the route's invoke).
        return new Artifact(id, "entrypoint.profile.service", "root", name, fileRel + "#" + name,
                "service " + name, "search " + name, fileRel + ":L4", fields, "entrypoint-xml", "gen-1",
                List.of(ev));
    }

    private static Artifact routeEntrypoint(String fileRel, String uri, String serviceName) {
        String id = "entrypoint.profile.service_route:" + fileRel + "#" + uri + "+get";
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("urlPatterns", List.of(uri));
        if (serviceName != null) {
            fields.put("serviceName", serviceName);
        }
        Evidence ev = new Evidence("entrypoint-xml", fileRel, 11, 13, "", "matched request-map",
                Confidence.INFERRED);
        return new Artifact(id, "entrypoint.profile.service_route", "root", uri, fileRel + "#" + uri,
                "route " + uri, "search " + uri, fileRel + ":L11", fields, "entrypoint-xml", "gen-1",
                List.of(ev));
    }

    @Test
    void mintsExactlyOneInvokesServiceLinkToTheNamedServiceNotCalls() {
        Artifact route = routeEntrypoint("webapp/WEB-INF/controller.xml", "/createFoo", "createFoo");
        Artifact service = serviceEntrypoint("framework/entity/servicedef/services.xml", "createFoo");

        List<Link> links = extractor.extract(List.of(route, service), sink::add);

        assertThat(sink).isEmpty();
        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo("entrypoint.profile.service_route.invokes_service");
            assertThat(l.type()).isNotEqualTo("calls");
            assertThat(l.sourceId()).isEqualTo(
                    "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createFoo+get");
            assertThat(l.targetId()).isEqualTo(
                    "entrypoint.profile.service:framework/entity/servicedef/services.xml#createFoo");
            assertThat(l.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(l.producer()).isEqualTo("entrypoint-xml");
            assertThat(l.evidence()).singleElement().satisfies(e -> {
                assertThat(e.producer()).isEqualTo("entrypoint-xml");
                assertThat(e.sourcePath()).isEqualTo("webapp/WEB-INF/controller.xml");
                assertThat(e.lineStart()).isEqualTo(11);
                assertThat(e.lineEnd()).isEqualTo(13);
                assertThat(e.confidence()).isEqualTo(Confidence.INFERRED);
                // FR-011: the reason names the routed service + the resolved service entrypoint.
                assertThat(e.reason()).contains("createFoo")
                        .contains("entrypoint.profile.service:"
                                + "framework/entity/servicedef/services.xml#createFoo");
            });
        });
    }

    @Test
    void joinEvidenceIsApproximateWhenRouteHasNoEndLine() {
        // FR-011/FR-017: when the route evidence carries no end line, the join link's evidence records
        // lineStart and leaves lineEnd=null (approximate) — never fabricated by repeating lineStart.
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("serviceName", "createFoo");
        Evidence ev = new Evidence("entrypoint-xml", "controller.xml", 11, null, "", "matched request-map",
                Confidence.INFERRED);
        Artifact route = new Artifact("entrypoint.profile.service_route:controller.xml#/x+get",
                "entrypoint.profile.service_route", "root", "/x", "controller.xml#/x", "route", "search",
                "controller.xml:L11", fields, "entrypoint-xml", "gen-1", List.of(ev));
        Artifact service = serviceEntrypoint("services.xml", "createFoo");

        List<Link> links = extractor.extract(List.of(route, service), sink::add);

        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.evidence()).singleElement().satisfies(e -> {
                    assertThat(e.lineStart()).isEqualTo(11);
                    assertThat(e.lineEnd()).isNull(); // approximate, NOT fabricated as lineStart.
                }));
        assertThat(sink).isEmpty();
    }

    @Test
    void unindexedServiceNameMintsNoLinkNonDangling() {
        // The route names a service with no indexed definition → no link (non-dangling guard).
        Artifact route = routeEntrypoint("controller.xml", "/ghost", "ghostService");
        Artifact other = serviceEntrypoint("services.xml", "differentService");

        assertThat(extractor.extract(List.of(route, other), sink::add)).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void routeWithNoServiceNameFieldMintsNoLink() {
        Artifact route = routeEntrypoint("controller.xml", "/x", null);
        Artifact service = serviceEntrypoint("services.xml", "anything");

        assertThat(extractor.extract(List.of(route, service), sink::add)).isEmpty();
        assertThat(sink).isEmpty();
    }

    @Test
    void manyRoutesIntoOneServiceIsBenignManyToOneNotAmbiguity() {
        Artifact routeA = routeEntrypoint("controller.xml", "/a", "shared");
        Artifact routeB = routeEntrypoint("controller.xml", "/b", "shared");
        Artifact service = serviceEntrypoint("services.xml", "shared");

        List<Link> links = extractor.extract(List.of(routeA, routeB, service), sink::add);

        assertThat(links).hasSize(2);
        assertThat(links).extracting(Link::sourceId).containsExactlyInAnyOrder(routeA.id(), routeB.id());
        assertThat(links).extracting(Link::targetId).containsOnly(service.id());
        assertThat(sink).isEmpty(); // many-to-one is benign, NOT ambiguity.
    }

    @Test
    void crossFileSameNameMintsOneJoinToLowestIdPlusAmbiguousServiceWarn() {
        // FR-003b: the same service name declared in TWO files → one join (lowest service id) + a WARN.
        Artifact route = routeEntrypoint("controller.xml", "/dup", "dupSvc");
        Artifact serviceA = serviceEntrypoint("a/services.xml", "dupSvc"); // id ...a/services.xml#dupSvc
        Artifact serviceZ = serviceEntrypoint("z/services.xml", "dupSvc"); // id ...z/services.xml#dupSvc

        // Pass in non-sorted order to prove the extractor sorts by id deterministically.
        List<Link> links = extractor.extract(List.of(route, serviceZ, serviceA), sink::add);

        String lowestId = "entrypoint.profile.service:a/services.xml#dupSvc";
        String otherId = "entrypoint.profile.service:z/services.xml#dupSvc";
        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.targetId()).isEqualTo(lowestId)); // exactly one join, to the lowest id.
        assertThat(sink).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("entrypoint.profile.ambiguous_service");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.producer()).isEqualTo("entrypoint-xml");
            assertThat(d.message()).contains("dupSvc").contains(lowestId).contains(otherId);
            // The diagnostic names every matched service entrypoint (both files).
            assertThat(d.affectedArtifactIds()).containsExactlyInAnyOrder(lowestId, otherId);
            assertThat(d.details()).containsEntry("primary", lowestId);
            assertThat(d.details()).containsEntry("serviceName", "dupSvc");
        });
    }
}
