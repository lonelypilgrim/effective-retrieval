package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 261 (T022, US1) — the {@code entrypoint.profile} artifact extractor: kind literal
 * {@code entrypoint.profile}; the FR-015 composite id formula (idAttributes joined by {@code +}, absent
 * attr → {@code ~none~} sentinel; the {@code (uri,method)} put/delete pair yields two distinct ids);
 * same-id collision → first-wins + {@code entrypoint.profile.duplicate_id} WARN; two rules matching the SAME
 * element with DIFFERENT idAttributes → two distinct artifacts, NO duplicate_id; {@code role.entry};
 * {@code urlPatterns} from urlAttribute (present/absent); INFERRED element-site evidence + reason.
 */
class EntrypointXmlArtifactExtractorTest {

    @TempDir
    Path projectRoot;

    private final EntrypointXmlArtifactExtractor extractor = new EntrypointXmlArtifactExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> ruleMap(String name, List<String> files, String element,
            Map<String, Object> where, List<String> idAttrs, String urlAttr, Map<String, Object> handler) {
        Map<String, Object> rule = new LinkedHashMap<>();
        if (name != null) {
            rule.put("name", name);
        }
        rule.put("files", files);
        rule.put("element", element);
        rule.put("where", where);
        rule.put("idAttributes", idAttrs);
        if (urlAttr != null) {
            rule.put("urlAttribute", urlAttr);
        }
        rule.put("handler", handler);
        return rule;
    }

    private static Map<String, Object> handlerMap(String child, Map<String, Object> where,
            String classAttr, String methodAttr) {
        Map<String, Object> h = new LinkedHashMap<>();
        if (child != null) {
            h.put("childElement", child);
        }
        h.put("where", where);
        h.put("classAttribute", classAttr);
        h.put("methodAttribute", methodAttr);
        return h;
    }

    private ProjectProfile profileWithRules(List<Map<String, Object>> rules) {
        Map<String, Object> pluginSettings = Map.of("entrypoint-xml", Map.of("rules", rules));
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "profile-hash-1");
    }

    private List<Artifact> extract(ProjectProfile profile) {
        return extractor.extract(projectRoot, profile, p -> true, sink::add);
    }

    @Test
    void mintsEntrypointProfileWithCompositeIdRoleEntryUrlPatternsAndEvidence() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root>\n"
                        + "  <request-map uri=\"/users\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.x.Users\" invoke=\"list\"/>\n"
                        + "  </request-map>\n"
                        + "</root>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleMap("ofbiz.controller",
                List.of("**/WEB-INF/controller.xml"), "request-map", Map.of(),
                List.of("uri", "method"), "uri",
                handlerMap("event", Map.of("type", "java"), "path", "invoke")))));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("entrypoint.profile");
            assertThat(a.id()).isEqualTo(
                    "entrypoint.profile:webapp/WEB-INF/controller.xml#/users+get");
            assertThat(a.fields().get(ArchitecturalRole.FIELD)).isEqualTo(ArchitecturalRole.ENTRY);
            assertThat(a.fields().get("urlPatterns")).isEqualTo(List.of("/users"));
            Evidence ev = a.evidence().get(0);
            assertThat(ev.sourcePath()).isEqualTo("webapp/WEB-INF/controller.xml");
            assertThat(ev.lineStart()).isEqualTo(2);
            // FR-017 / constitution III: the request-map spans lines 2..4 — record the TRUE end line, never
            // a fabricated single-line end (lineEnd MUST be the real end, strictly greater than lineStart).
            assertThat(ev.lineEnd()).isEqualTo(4);
            assertThat(ev.lineEnd()).isGreaterThan(ev.lineStart());
            assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(ev.producer()).isEqualTo("entrypoint-xml");
            assertThat(ev.reason()).contains("request-map").contains("ofbiz.controller");
        });
    }

    @Test
    void absentIdAttributeEncodedAsNoneSentinel() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/edit\">"
                        + "<event type=\"java\" path=\"com.x.E\" invoke=\"e\"/></request-map></root>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleMap("r",
                List.of("**/controller.xml"), "request-map", Map.of(), List.of("uri", "method"), "uri",
                handlerMap("event", Map.of(), "path", "invoke")))));

        assertThat(artifacts).singleElement().satisfies(a ->
                assertThat(a.id()).isEqualTo(
                        "entrypoint.profile:webapp/WEB-INF/controller.xml#/edit+~none~"));
    }

    @Test
    void uriMethodPutDeleteCollisionYieldsTwoDistinctIds() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root>\n"
                        + "  <request-map uri=\"entity/change\" method=\"put\">"
                        + "<event type=\"java\" path=\"com.x.E\" invoke=\"put\"/></request-map>\n"
                        + "  <request-map uri=\"entity/change\" method=\"delete\">"
                        + "<event type=\"java\" path=\"com.x.E\" invoke=\"del\"/></request-map>\n"
                        + "</root>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleMap("r",
                List.of("**/controller.xml"), "request-map", Map.of(), List.of("uri", "method"), "uri",
                handlerMap("event", Map.of(), "path", "invoke")))));

        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#entity/change+put",
                "entrypoint.profile:webapp/WEB-INF/controller.xml#entity/change+delete");
        assertThat(sink).noneMatch(d -> d.code().equals("entrypoint.profile.duplicate_id"));
    }

    @Test
    void sameIdCollisionFirstWinsWithDuplicateIdWarn() throws Exception {
        // Two request-maps with the SAME (uri) → same composite id; first (doc order) wins.
        write("webapp/WEB-INF/controller.xml",
                "<root>\n"
                        + "  <request-map uri=\"/dup\">"
                        + "<event type=\"java\" path=\"com.x.First\" invoke=\"a\"/></request-map>\n"
                        + "  <request-map uri=\"/dup\">"
                        + "<event type=\"java\" path=\"com.x.Second\" invoke=\"b\"/></request-map>\n"
                        + "</root>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleMap("r",
                List.of("**/controller.xml"), "request-map", Map.of(), List.of("uri"), "uri",
                handlerMap("event", Map.of(), "path", "invoke")))));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.id()).isEqualTo("entrypoint.profile:webapp/WEB-INF/controller.xml#/dup");
            // first-wins: the surviving artifact is the doc-order-first one (line 2).
            assertThat(a.evidence().get(0).lineStart()).isEqualTo(2);
        });
        assertThat(sink).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("entrypoint.profile.duplicate_id");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.message()).contains("entrypoint.profile:webapp/WEB-INF/controller.xml#/dup");
        });
    }

    @Test
    void twoRulesSameElementDifferentIdAttributesYieldTwoArtifactsNoDuplicateId() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\" method=\"get\">"
                        + "<event type=\"java\" path=\"com.x.H\" invoke=\"h\"/></request-map></root>\n");

        Map<String, Object> ruleA = ruleMap("byUri", List.of("**/controller.xml"), "request-map",
                Map.of(), List.of("uri"), "uri", handlerMap("event", Map.of(), "path", "invoke"));
        Map<String, Object> ruleB = ruleMap("byUriMethod", List.of("**/controller.xml"), "request-map",
                Map.of(), List.of("uri", "method"), "uri",
                handlerMap("event", Map.of(), "path", "invoke"));

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleA, ruleB)));

        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/x",
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/x+get");
        assertThat(sink).noneMatch(d -> d.code().equals("entrypoint.profile.duplicate_id"));
    }

    @Test
    void absentUrlAttributeYieldsNoUrlPatterns() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\">"
                        + "<event type=\"java\" path=\"com.x.H\" invoke=\"h\"/></request-map></root>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleMap("r",
                List.of("**/controller.xml"), "request-map", Map.of(), List.of("uri"), null,
                handlerMap("event", Map.of(), "path", "invoke")))));

        assertThat(artifacts).singleElement().satisfies(a ->
                assertThat(a.fields()).doesNotContainKey("urlPatterns"));
    }

    @Test
    void noRulesConfiguredMintsNothing() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\"/></root>\n");
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "h");

        assertThat(extract(profile)).isEmpty();
        assertThat(sink).isEmpty();
    }

    // ----------------------------------------------------------------- Feature 262 (T022)

    private static Map<String, Object> serviceRuleMap() {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("where", Map.of("engine", "java"));
        handler.put("classAttribute", "location");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service");
        rule.put("name", "ofbiz.service");
        rule.put("files", List.of("**/*services*.xml"));
        rule.put("element", "service");
        rule.put("idAttributes", List.of("name"));
        rule.put("handler", handler);
        rule.put("engineAttribute", "engine");
        rule.put("declaredTargetAttributes", List.of("default-entity-name", "location"));
        return rule;
    }

    private static Map<String, Object> serviceRouteRuleMap() {
        Map<String, Object> join = new LinkedHashMap<>();
        join.put("childElement", "event");
        join.put("where", Map.of("type", List.of("service", "service-multi")));
        join.put("nameAttribute", "invoke");
        join.put("targetKind", "entrypoint.profile.service");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("kind", "entrypoint.profile.service_route");
        rule.put("name", "ofbiz.controller.service");
        rule.put("files", List.of("**/controller.xml"));
        rule.put("element", "request-map");
        rule.put("idAttributes", List.of("uri", "method"));
        rule.put("urlAttribute", "uri");
        rule.put("join", join);
        return rule;
    }

    @Test
    void mintsServiceEntrypointWithKindPrefixedIdEngineAndDeclaredTargetEntityName() throws Exception {
        // services.xml carries NO default namespace; the <service> matches by local name.
        write("framework/entity/servicedef/services.xml",
                "<services>\n"
                        + "  <service name=\"createFoo\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Foo\"/>\n"
                        + "</services>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(serviceRuleMap())));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("entrypoint.profile.service");
            assertThat(a.id()).isEqualTo(
                    "entrypoint.profile.service:framework/entity/servicedef/services.xml#createFoo");
            // The `name` field is the join key (matched by the route's invoke).
            assertThat(a.name()).isEqualTo("createFoo");
            assertThat(a.fields().get(ArchitecturalRole.FIELD)).isEqualTo(ArchitecturalRole.ENTRY);
            assertThat(a.fields().get("engine")).isEqualTo("entity-auto");
            assertThat(a.fields().get("declaredTarget")).isEqualTo("Foo");
            // entity-auto → NO java handler fields (engine where(java) fails).
            assertThat(a.fields()).doesNotContainKey("handlerType");
            Evidence ev = a.evidence().get(0);
            assertThat(ev.confidence()).isEqualTo(Confidence.INFERRED);
            assertThat(ev.reason()).contains("service").contains("ofbiz.service");
        });
    }

    @Test
    void mintsJavaServiceEntrypointWithHandlerFieldsAndLocationDeclaredTarget() throws Exception {
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createBar\" engine=\"java\" "
                        + "location=\"com.x.Bar\" invoke=\"create\"/>\n"
                        + "</services>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(serviceRuleMap())));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("entrypoint.profile.service");
            assertThat(a.fields().get("engine")).isEqualTo("java");
            assertThat(a.fields().get("declaredTarget")).isEqualTo("com.x.Bar");
            assertThat(a.fields().get("handlerType")).isEqualTo("com.x.Bar");
            assertThat(a.fields().get("handlerMethod")).isEqualTo("create");
        });
    }

    @Test
    void mintsServiceRouteEntrypointWithPersistedServiceNameAndNoHandlerFields() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/createFoo\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createFoo\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(serviceRouteRuleMap())));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("entrypoint.profile.service_route");
            assertThat(a.id()).isEqualTo(
                    "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/createFoo+get");
            assertThat(a.fields().get("serviceName")).isEqualTo("createFoo");
            assertThat(a.fields().get("urlPatterns")).isEqualTo(List.of("/createFoo"));
            // A route artifact carries NO handler fields → it mints NO *.handled_by (its hop-1 is the join).
            assertThat(a.fields()).doesNotContainKey("handlerType");
            assertThat(a.fields()).doesNotContainKey("handlerMethod");
        });
    }

    @Test
    void serviceMultiRoutePersistsServiceName() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/batch\" method=\"post\">\n"
                        + "    <event type=\"service-multi\" invoke=\"batchUpdate\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(serviceRouteRuleMap())));

        assertThat(artifacts).singleElement().satisfies(a ->
                assertThat(a.fields().get("serviceName")).isEqualTo("batchUpdate"));
    }

    @Test
    void defaultKindRuleMintsByteIdenticalEntrypointProfileIdPrefix() throws Exception {
        // FR-009 / FR-003a: a 261-shaped rule (no `kind`) mints the BYTE-IDENTICAL entrypoint.profile id.
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/users\" method=\"get\">"
                        + "<event type=\"java\" path=\"com.x.Users\" invoke=\"list\"/></request-map></root>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleMap("ofbiz.controller",
                List.of("**/WEB-INF/controller.xml"), "request-map", Map.of(),
                List.of("uri", "method"), "uri",
                handlerMap("event", Map.of("type", "java"), "path", "invoke")))));

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("entrypoint.profile");
            assertThat(a.id()).isEqualTo(
                    "entrypoint.profile:webapp/WEB-INF/controller.xml#/users+get");
        });
    }

    @Test
    void oneControllerYieldsBothDirectJavaAndServiceRouteAsDistinctKindsNoOverwrite() throws Exception {
        // FR-003a: a controller.xml with a java request-map AND a service request-map yields the direct
        // java route as entrypoint.profile (ONLY for the java request-map) AND the service route as
        // entrypoint.profile.service_route (ONLY for the service request-map). The child event-type filter
        // GATES the MINT (not just the link): a childElement-bearing handler/join mints only when a matching
        // child element is actually found — so the java request-map mints NO service_route and the service
        // request-map mints NO direct entrypoint.profile (no cross-kind pollution).
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/direct\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.x.H\" invoke=\"h\"/>\n"
                        + "  </request-map>\n"
                        + "  <request-map uri=\"/svc\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createFoo\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");

        // The 261 direct-java rule (default kind, childElement=event where type=java) + the 262 service-route
        // rule, both over controller.xml. Neither gates by event type at the ELEMENT level (no `where` on the
        // request-map); the gate is on the CHILD event type.
        Map<String, Object> directRule = ruleMap("ofbiz.controller.java",
                List.of("**/WEB-INF/controller.xml"), "request-map", Map.of(),
                List.of("uri", "method"), "uri",
                handlerMap("event", Map.of("type", "java"), "path", "invoke"));

        List<Artifact> artifacts = extract(profileWithRules(List.of(directRule, serviceRouteRuleMap())));

        // FR-003a gate: the java request-map mints ONLY entrypoint.profile (it has a java child); the service
        // request-map mints ONLY entrypoint.profile.service_route (it has a service child). Exactly TWO — no
        // cross-kind artifact for either request-map.
        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/direct+get",
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/svc+get");
        // The /svc service-route captured the service name (its event is type=service).
        assertThat(artifacts).filteredOn(a -> a.id().equals(
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/svc+get"))
                .singleElement().satisfies(a ->
                        assertThat(a.fields().get("serviceName")).isEqualTo("createFoo"));
        // The java route still carries its resolved handler (byte-identical 261 behavior).
        assertThat(artifacts).filteredOn(a -> a.id().equals(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/direct+get"))
                .singleElement().satisfies(a ->
                        assertThat(a.fields().get("handlerType")).isEqualTo("com.x.H"));
        assertThat(sink).noneMatch(d -> d.code().equals("entrypoint.profile.duplicate_id"));
    }

    @Test
    void childElementGatedRulesMintOnlyWhenAMatchingChildIsFoundAndServiceDefMintsUnconditionally()
            throws Exception {
        // FR-003a (the defect under test) — THREE request-maps over the SAME controller.xml: one java event,
        // one service event, one VIEW-ONLY (no java/service event). With BOTH childElement-bearing route
        // rules (the 261 direct-java handler rule + the 262 service-route join rule) declared, assert EXACTLY:
        //   java request-map      → ONE entrypoint.profile, NO entrypoint.profile.service_route
        //   service request-map   → ONE entrypoint.profile.service_route, NO entrypoint.profile
        //   view-only request-map → ZERO route artifacts from either rule
        // AND the service-def rule (handler `where` on the matched element itself, NO childElement) MINTS
        // EVERY service unconditionally (a non-java service still mints — the engine `where` gates only the
        // handler LINK, not the mint).
        write("webapp/WEB-INF/controller.xml",
                "<site-conf xmlns=\"http://ofbiz.apache.org/Site-Conf\">\n"
                        + "  <request-map uri=\"/java\" method=\"get\">\n"
                        + "    <event type=\"java\" path=\"com.x.H\" invoke=\"h\"/>\n"
                        + "  </request-map>\n"
                        + "  <request-map uri=\"/svc\" method=\"get\">\n"
                        + "    <event type=\"service\" invoke=\"createFoo\"/>\n"
                        + "  </request-map>\n"
                        + "  <request-map uri=\"/view\" method=\"get\">\n"
                        + "    <response name=\"success\" type=\"view\" value=\"Page\"/>\n"
                        + "  </request-map>\n"
                        + "</site-conf>\n");
        write("framework/services.xml",
                "<services>\n"
                        + "  <service name=\"createFoo\" engine=\"entity-auto\" "
                        + "default-entity-name=\"Foo\"/>\n"
                        + "  <service name=\"createBar\" engine=\"java\" "
                        + "location=\"com.x.Bar\" invoke=\"create\"/>\n"
                        + "</services>\n");

        Map<String, Object> directRule = ruleMap("ofbiz.controller.java",
                List.of("**/WEB-INF/controller.xml"), "request-map", Map.of(),
                List.of("uri", "method"), "uri",
                handlerMap("event", Map.of("type", "java"), "path", "invoke"));

        List<Artifact> artifacts = extract(profileWithRules(
                List.of(directRule, serviceRouteRuleMap(), serviceRuleMap())));

        // The java request-map mints ONLY entrypoint.profile; the service request-map mints ONLY
        // entrypoint.profile.service_route; the view-only request-map mints NEITHER route kind; and BOTH
        // services mint (the non-java entity-auto service still mints).
        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/java+get",
                "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/svc+get",
                "entrypoint.profile.service:framework/services.xml#createFoo",
                "entrypoint.profile.service:framework/services.xml#createBar");

        // No view-only route artifact of EITHER kind.
        assertThat(artifacts).extracting(Artifact::id)
                .doesNotContain(
                        "entrypoint.profile:webapp/WEB-INF/controller.xml#/view+get",
                        "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/view+get",
                        // No cross-kind artifact for the java / service request-maps either.
                        "entrypoint.profile.service_route:webapp/WEB-INF/controller.xml#/java+get",
                        "entrypoint.profile:webapp/WEB-INF/controller.xml#/svc+get");

        // The non-java service mints unconditionally and carries its engine, with NO handler (engine != java).
        assertThat(artifacts).filteredOn(a -> a.id().equals(
                "entrypoint.profile.service:framework/services.xml#createFoo"))
                .singleElement().satisfies(a -> {
                    assertThat(a.fields().get("engine")).isEqualTo("entity-auto");
                    assertThat(a.fields()).doesNotContainKey("handlerType");
                });
    }

    @Test
    void parseErrorOnOneFileDoesNotBlockOthers() throws Exception {
        write("webapp/WEB-INF/bad.xml", "<root><request-map uri=\"/a\"></root>\n"); // malformed
        write("webapp/WEB-INF/good.xml",
                "<root><request-map uri=\"/b\">"
                        + "<event type=\"java\" path=\"com.x.H\" invoke=\"h\"/></request-map></root>\n");

        List<Artifact> artifacts = extract(profileWithRules(List.of(ruleMap("r",
                List.of("**/WEB-INF/*.xml"), "request-map", Map.of(), List.of("uri"), "uri",
                handlerMap("event", Map.of(), "path", "invoke")))));

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "entrypoint.profile:webapp/WEB-INF/good.xml#/b");
        assertThat(sink).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("entrypoint.profile.parse_error");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.sourceLocation()).isEqualTo("webapp/WEB-INF/bad.xml");
        });
    }

    /** Feature 533 (T020): the oversize branch is a too_large skip receipt, the malformed branch a parse failure. */
    @Test
    void oversizeIsATooLargeSkipAndMalformedIsAParseFailure() throws Exception {
        write("webapp/WEB-INF/bad.xml", "<root><request-map uri=\"/a\"></root>\n"); // malformed
        Path big = projectRoot.resolve("webapp/WEB-INF/big.xml");
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(big.toFile(), "rw")) {
            file.setLength(EntrypointXmlArtifactExtractor.MAX_FILE_SIZE_BYTES + 1);
        }

        assertThat(extract(profileWithRules(List.of(ruleMap("r", List.of("**/WEB-INF/*.xml"), "request-map",
                Map.of(), List.of("uri"), "uri", handlerMap("event", Map.of(), "path", "invoke")))))).isEmpty();

        Map<String, Diagnostic> byPath = new LinkedHashMap<>();
        sink.forEach(d -> byPath.put(d.sourceLocation(), d));
        assertThat(byPath.keySet()).containsExactlyInAnyOrder("webapp/WEB-INF/bad.xml", "webapp/WEB-INF/big.xml");
        Diagnostic oversize = byPath.get("webapp/WEB-INF/big.xml");
        assertThat(oversize.code()).isEqualTo("entrypoint.profile.parse_error");
        assertThat(oversize.details()).containsEntry("skipReason", "too_large")
                .containsEntry("cap", EntrypointXmlArtifactExtractor.MAX_FILE_SIZE_BYTES);
        assertThat(io.effective.retrieval.core.api.plugin.skip.SkipReceiptRules.classify(oversize))
                .contains(io.effective.retrieval.core.api.plugin.skip.SkipCategory.TOO_LARGE);
        assertThat(byPath.get("webapp/WEB-INF/bad.xml").details()).doesNotContainKey("skipReason");
        assertThat(io.effective.retrieval.core.api.plugin.skip.SkipReceiptRules.classify(
                byPath.get("webapp/WEB-INF/bad.xml")))
                .contains(io.effective.retrieval.core.api.plugin.skip.SkipCategory.PARSE_FAILED);
    }
}
