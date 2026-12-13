package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 261 (T023/T040/T050) — the name→method scan link extractor: matches an entrypoint.profile's
 * handler FQCN + bare method name against indexed {@code java.method} ids (ignoring signature) → mints one
 * {@code entrypoint.profile.handled_by} link per candidate. 1-match happy path (US1); 0-match non-dangling
 * (US2); N-match overload fan-out (US3, one link per overload). The link type is NOT {@code calls}; link
 * evidence carries producer/path/range/INFERRED/reason naming the resolved FQCN#method.
 */
class EntrypointXmlHandlerLinkExtractorTest {

    private final EntrypointXmlHandlerLinkExtractor extractor = new EntrypointXmlHandlerLinkExtractor();

    private static Artifact entrypoint(String id, String fqcn, String method, String path, int line) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        if (fqcn != null) {
            fields.put("handlerType", fqcn);
        }
        if (method != null) {
            fields.put("handlerMethod", method);
        }
        Evidence ev = new Evidence("entrypoint-xml", path, line, line, "", "matched request-map",
                Confidence.INFERRED);
        return new Artifact(id, "entrypoint.profile", "root", "/x", id, "summary", "search", path + ":L"
                + line, fields, "entrypoint-xml", "gen-1", List.of(ev));
    }

    /** Entrypoint carrying the matcher-captured handler element line range (handlerLineStart/End). */
    private static Artifact entrypointWithHandlerRange(String id, String fqcn, String method, String path,
            int elementLine, int handlerStart, int handlerEnd) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("handlerType", fqcn);
        fields.put("handlerMethod", method);
        fields.put("handlerLineStart", handlerStart);
        fields.put("handlerLineEnd", handlerEnd);
        Evidence ev = new Evidence("entrypoint-xml", path, elementLine, elementLine + 2, "",
                "matched request-map", Confidence.INFERRED);
        return new Artifact(id, "entrypoint.profile", "root", "/x", id, "summary", "search", path + ":L"
                + elementLine, fields, "entrypoint-xml", "gen-1", List.of(ev));
    }

    private static Artifact javaMethod(String id) {
        Evidence ev = new Evidence("java-source", "src/main/java/H.java", 1, 1, "", "method",
                Confidence.EXACT);
        return new Artifact(id, "java.method", "root", "m", id, "summary", "search",
                "src/main/java/H.java:L1", Map.of(), "java-source", "gen-1", List.of(ev));
    }

    @Test
    void oneMatchMintsExactlyOneHandledByLinkNotCalls() {
        Artifact entry = entrypoint("entrypoint.profile:c.xml#/x", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7);
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        List<Link> links = extractor.extract(List.of(entry, target));

        assertThat(links).singleElement().satisfies(l -> {
            assertThat(l.type()).isEqualTo("entrypoint.profile.handled_by");
            assertThat(l.type()).isNotEqualTo("calls");
            assertThat(l.sourceId()).isEqualTo("entrypoint.profile:c.xml#/x");
            assertThat(l.targetId()).isEqualTo("java.method:com.x.H#doX(int)");
            assertThat(l.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(l.producer()).isEqualTo("entrypoint-xml");
            assertThat(l.evidence()).singleElement().satisfies(e -> {
                assertThat(e.producer()).isEqualTo("entrypoint-xml");
                assertThat(e.sourcePath()).isEqualTo("webapp/WEB-INF/c.xml");
                assertThat(e.lineStart()).isEqualTo(7);
                assertThat(e.confidence()).isEqualTo(Confidence.INFERRED);
                assertThat(e.reason()).contains("com.x.H").contains("doX");
            });
        });
    }

    @Test
    void linkEvidenceUsesHandlerElementTrueLineRangeWhenCaptured() {
        // FR-017 / constitution III: when the matcher captured the handler element's true line range, the
        // link evidence records that exact range (handlerLineStart..handlerLineEnd), NOT a fabricated one.
        Artifact entry = entrypointWithHandlerRange("entrypoint.profile:c.xml#/x", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7, 8, 10);
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        List<Link> links = extractor.extract(List.of(entry, target));

        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.evidence()).singleElement().satisfies(e -> {
                    assertThat(e.lineStart()).isEqualTo(8);
                    assertThat(e.lineEnd()).isEqualTo(10);
                }));
    }

    @Test
    void linkEvidenceLineEndIsNullApproximateWhenHandlerRangeAbsent() {
        // FR-017: with NO captured handler range we record lineStart and leave lineEnd=null (approximate) —
        // we NEVER fabricate lineEnd by repeating lineStart.
        Artifact entry = entrypoint("entrypoint.profile:c.xml#/x", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7);
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        List<Link> links = extractor.extract(List.of(entry, target));

        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.evidence()).singleElement().satisfies(e -> {
                    assertThat(e.lineStart()).isEqualTo(7);
                    assertThat(e.lineEnd()).isNull();
                }));
    }

    // ------------------------------------------------- Feature 338: the two-regime precision split
    //
    // This producer is the clearest illustration of why EvidencePrecision exists. Both regimes below
    // record a lineStart; nothing in the recorded coordinates distinguishes them, and before 338 the
    // served evidence was identical in kind. The captured-range regime bounds the handler element;
    // the fallback regime records the MATCHED ELEMENT's start line for a handler that begins at or
    // after it, and deliberately leaves lineEnd null rather than fabricating one.
    //
    // The two cells assert exact members, never isNotNull(): a test that only demanded "some
    // precision was stated" would pass against a site that stated the WRONG one, which is the only
    // failure mode this split can have.

    @Test
    void capturedHandlerRangeRegimeDeclaresExactRange() {
        Artifact entry = entrypointWithHandlerRange("entrypoint.profile:c.xml#/x", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7, 8, 10);
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        List<Link> links = extractor.extract(List.of(entry, target));

        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.evidence()).singleElement().satisfies(e -> {
                    // Bound to the coordinates, so the cell fails if the branch is taken for the
                    // wrong artifact shape rather than only if the member is wrong.
                    assertThat(e.lineStart()).isEqualTo(8);
                    assertThat(e.lineEnd()).isEqualTo(10);
                    assertThat(e.precision()).isEqualTo(EvidencePrecision.EXACT_RANGE);
                }));
    }

    @Test
    void absentHandlerRangeRegimeDeclaresPartialLine() {
        Artifact entry = entrypoint("entrypoint.profile:c.xml#/x", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7);
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        List<Link> links = extractor.extract(List.of(entry, target));

        assertThat(links).singleElement().satisfies(l ->
                assertThat(l.evidence()).singleElement().satisfies(e -> {
                    assertThat(e.lineStart()).isEqualTo(7);
                    assertThat(e.lineEnd()).isNull();
                    assertThat(e.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
                }));
    }

    @Test
    void theTwoRegimesDeclareDifferentPrecisionsInTheSamePass() {
        // The pair is the point: one extract() call, two entrypoints differing ONLY in whether the
        // matcher captured a handler range, and the served precisions differ. A single site choosing
        // its member from the line arguments could not be told apart from this by either cell above
        // alone — but it also could not be told apart from a hardcoded member, and this cell can.
        Artifact ranged = entrypointWithHandlerRange("entrypoint.profile:c.xml#/ranged", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7, 8, 10);
        Artifact approximate = entrypoint("entrypoint.profile:c.xml#/approx", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 20);
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        List<Link> links = extractor.extract(List.of(ranged, approximate, target));

        assertThat(links).hasSize(2);
        assertThat(links).filteredOn(l -> l.sourceId().endsWith("/ranged")).singleElement()
                .satisfies(l -> assertThat(l.evidence().get(0).precision())
                        .isEqualTo(EvidencePrecision.EXACT_RANGE));
        assertThat(links).filteredOn(l -> l.sourceId().endsWith("/approx")).singleElement()
                .satisfies(l -> assertThat(l.evidence().get(0).precision())
                        .isEqualTo(EvidencePrecision.PARTIAL_LINE));
    }

    @Test
    void zeroMatchMintsNoLinkNonDangling() {
        // The named method is not indexed (wrong FQCN) → no link (non-dangling guard).
        Artifact entry = entrypoint("entrypoint.profile:c.xml#/x", "com.x.Missing", "doX",
                "webapp/WEB-INF/c.xml", 7);
        Artifact other = javaMethod("java.method:com.x.H#doX(int)");

        assertThat(extractor.extract(List.of(entry, other))).isEmpty();
    }

    @Test
    void entrypointWithNoHandlerFieldsMintsNoLink() {
        // Child-handler miss path: handlerType/handlerMethod absent → no link.
        Artifact entry = entrypoint("entrypoint.profile:c.xml#/x", null, null, "webapp/WEB-INF/c.xml", 7);
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        assertThat(extractor.extract(List.of(entry, target))).isEmpty();
    }

    @Test
    void overloadedNameMintsOneLinkPerOverload() {
        Artifact entry = entrypoint("entrypoint.profile:c.xml#/x", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7);
        Artifact a = javaMethod("java.method:com.x.H#doX(int)");
        Artifact b = javaMethod("java.method:com.x.H#doX(java.lang.String)");
        // A different method on the same class must NOT match.
        Artifact c = javaMethod("java.method:com.x.H#other()");

        List<Link> links = extractor.extract(List.of(entry, a, b, c));

        assertThat(links).extracting(Link::targetId).containsExactlyInAnyOrder(
                "java.method:com.x.H#doX(int)", "java.method:com.x.H#doX(java.lang.String)");
        assertThat(links).allSatisfy(l ->
                assertThat(l.type()).isEqualTo("entrypoint.profile.handled_by"));
    }

    @Test
    void differentClassSameMethodNameDoesNotMatch() {
        Artifact entry = entrypoint("entrypoint.profile:c.xml#/x", "com.x.H", "doX",
                "webapp/WEB-INF/c.xml", 7);
        Artifact wrongClass = javaMethod("java.method:com.y.Other#doX(int)");

        assertThat(extractor.extract(List.of(entry, wrongClass))).isEmpty();
    }

    // ----------------------------------------------------------------- Feature 262 (T023)

    /** A service-kind entrypoint carrying java handler fields (engine=java). */
    private static Artifact serviceEntrypoint(String id, String location, String invoke) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("engine", "java");
        fields.put("handlerType", location);
        fields.put("handlerMethod", invoke);
        Evidence ev = new Evidence("entrypoint-xml", "services.xml", 4, 4, "", "matched service",
                Confidence.INFERRED);
        return new Artifact(id, "entrypoint.profile.service", "root", "svc", id, "summary", "search",
                "services.xml:L4", fields, "entrypoint-xml", "gen-1", List.of(ev));
    }

    /** A service_route entrypoint — carries serviceName but NO handler fields. */
    private static Artifact serviceRouteEntrypoint(String id, String serviceName) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.entry");
        fields.put("serviceName", serviceName);
        Evidence ev = new Evidence("entrypoint-xml", "controller.xml", 11, 13, "", "matched request-map",
                Confidence.INFERRED);
        return new Artifact(id, "entrypoint.profile.service_route", "root", "/x", id, "summary", "search",
                "controller.xml:L11", fields, "entrypoint-xml", "gen-1", List.of(ev));
    }

    @Test
    void javaServiceMintsServiceHandledByLinkType() {
        Artifact service = serviceEntrypoint(
                "entrypoint.profile.service:services.xml#createBar", "com.x.Bar", "create");
        Artifact target = javaMethod("java.method:com.x.Bar#create()");

        List<Link> links = extractor.extract(List.of(service, target));

        assertThat(links).singleElement().satisfies(l -> {
            // The terminal link type is derived from the artifact kind → <kind>.handled_by.
            assertThat(l.type()).isEqualTo("entrypoint.profile.service.handled_by");
            assertThat(l.sourceId()).isEqualTo("entrypoint.profile.service:services.xml#createBar");
            assertThat(l.targetId()).isEqualTo("java.method:com.x.Bar#create()");
            assertThat(l.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(l.producer()).isEqualTo("entrypoint-xml");
            // Full evidence (FR-011): producer/path/INFERRED + reason naming the resolved FQCN#method.
            assertThat(l.evidence()).singleElement().satisfies(e -> {
                assertThat(e.producer()).isEqualTo("entrypoint-xml");
                assertThat(e.sourcePath()).isEqualTo("services.xml");
                assertThat(e.confidence()).isEqualTo(Confidence.INFERRED);
                assertThat(e.reason()).contains("com.x.Bar").contains("create");
            });
        });
    }

    @Test
    void serviceRouteArtifactMintsZeroHandledByLinks() {
        // Plan-gate finding 1 (NEGATIVE): a service_route has no handler fields → ZERO *.handled_by.
        Artifact route = serviceRouteEntrypoint(
                "entrypoint.profile.service_route:controller.xml#/x+get", "createBar");
        Artifact target = javaMethod("java.method:com.x.Bar#create()");

        assertThat(extractor.extract(List.of(route, target))).isEmpty();
    }

    @Test
    void java261AndServiceTerminalsAreMintedSideBySideWithDistinctLinkTypes() {
        // 261 entrypoint.profile still mints entrypoint.profile.handled_by (byte-identical); the service
        // kind mints entrypoint.profile.service.handled_by — both in the SAME pass, kind-parameterized.
        Artifact route = entrypoint("entrypoint.profile:controller.xml#/u", "com.x.H", "doX",
                "controller.xml", 3);
        Artifact service = serviceEntrypoint(
                "entrypoint.profile.service:services.xml#s", "com.x.H", "doX");
        Artifact target = javaMethod("java.method:com.x.H#doX(int)");

        List<Link> links = extractor.extract(List.of(route, service, target));

        assertThat(links).extracting(Link::type).containsExactlyInAnyOrder(
                "entrypoint.profile.handled_by", "entrypoint.profile.service.handled_by");
    }

    @Test
    void javaServiceWithUnindexedLocationInvokeMintsNoTerminalLink() {
        // engine=java but the named location#invoke is not indexed → no terminal link (non-dangling).
        Artifact service = serviceEntrypoint(
                "entrypoint.profile.service:services.xml#ghost", "com.x.Ghost", "create");
        Artifact unrelated = javaMethod("java.method:com.x.Other#thing()");

        assertThat(extractor.extract(List.of(service, unrelated))).isEmpty();
    }
}
