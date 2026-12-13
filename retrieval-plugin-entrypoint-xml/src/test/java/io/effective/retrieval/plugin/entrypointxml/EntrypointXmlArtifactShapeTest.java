package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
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
 * Feature 261 — pins the non-id, non-evidence fields of the minted {@code entrypoint.profile} artifact:
 * the reason string (names the matched element + the rule label, or the element when no name), the
 * handlerType/handlerMethod fields the link extractor consumes, the searchableText, and the generationId
 * (the profile hash when present, the default otherwise). Exact assertions (TQ-003).
 */
class EntrypointXmlArtifactShapeTest {

    @TempDir
    Path projectRoot;

    private final EntrypointXmlArtifactExtractor extractor = new EntrypointXmlArtifactExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> rule(String name) {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("childElement", "event");
        handler.put("where", Map.of("type", "java"));
        handler.put("classAttribute", "path");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> r = new LinkedHashMap<>();
        if (name != null) {
            r.put("name", name);
        }
        r.put("files", List.of("**/controller.xml"));
        r.put("element", "request-map");
        r.put("idAttributes", List.of("uri"));
        r.put("urlAttribute", "uri");
        r.put("handler", handler);
        return r;
    }

    private ProjectProfile profile(Map<String, Object> rule, String hash) {
        return new ProjectProfile("t", projectRoot, List.of(), List.of(),
                Map.of("entrypoint-xml", Map.of("rules", List.of(rule))), List.of(), Map.of(), hash);
    }

    private void writeController() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\">"
                        + "<event type=\"java\" path=\"com.x.H\" invoke=\"go\"/></request-map></root>\n");
    }

    @Test
    void reasonNamesElementAndRuleLabelAndHandlerFieldsArePopulated() throws Exception {
        writeController();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule("ofbiz.controller"),
                "profile-hash-7"), p -> true, sink::add);

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.evidence().get(0).reason())
                    .isEqualTo("matched request-map via rule ofbiz.controller");
            assertThat(a.fields().get("handlerType")).isEqualTo("com.x.H");
            assertThat(a.fields().get("handlerMethod")).isEqualTo("go");
            assertThat(a.name()).isEqualTo("/x");
            assertThat(a.searchableText()).contains("/x").contains("com.x.H").contains("go");
            assertThat(a.summary()).contains("/x").contains("com.x.H").contains("go");
            // generationId is the profile hash when present.
            assertThat(a.generationId()).isEqualTo("profile-hash-7");
        });
    }

    @Test
    void reasonNamesElementWhenRuleHasNoLabel() throws Exception {
        writeController();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule(null), null), p -> true,
                sink::add);

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.evidence().get(0).reason()).isEqualTo("matched request-map via rule request-map");
            // No profile hash → the default artifacts generation.
            assertThat(a.generationId()).isEqualTo("artifacts-1");
        });
    }

    @Test
    void childPresentButWhereFailsMintsNoEntrypoint() throws Exception {
        // FR-003a (Feature 262): a childElement-bearing handler rule (childElement=event, where=type:java)
        // mints ONLY when a child element MATCHING `where` is found. An <event type="groovy"> is present but
        // FAILS where(type=java) → it is NOT a matching child → NO entrypoint is minted (the request-map is
        // not a java route). This corrects the pre-FR-003a over-broad mint (every request-map regardless of
        // child event type).
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\">"
                        + "<event type=\"groovy\" path=\"com.x.H\" invoke=\"go\"/></request-map></root>\n");

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule("r"), "h"), p -> true,
                sink::add);

        assertThat(artifacts).isEmpty();
    }

    @Test
    void matchingChildButClassMethodAbsentStillMintsEntrypointWithoutHandlerFields() throws Exception {
        // FR-003a boundary: a child element that PASSES `where` (type=java) but whose class/method attrs are
        // absent is the 261 zero-match path — the request-map IS a java route, so the entrypoint IS minted
        // (gated on the matching child being FOUND), just without handler fields. This is distinct from the
        // where-fails case above: matched-child gates the MINT; class/method gates the handler FIELDS.
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\">"
                        + "<event type=\"java\"/></request-map></root>\n"); // no path/invoke attrs.

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule("r"), "h"), p -> true,
                sink::add);

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.id()).isEqualTo("entrypoint.profile:webapp/WEB-INF/controller.xml#/x");
            assertThat(a.fields()).doesNotContainKeys("handlerType", "handlerMethod");
        });
    }

    // ----------------------------------------------------------------- Feature 510 (T004, FR-002)

    @Test
    void classOnlyHandlerPutsItsValueInTheSearchTextAndSummary() throws Exception {
        // The event names a handler bean and no method. The handler fields are recorded so the link pass can
        // resolve the bean (510). Feature 511 (FR-001/FR-002) puts the value in the class slot of the text
        // and after an arrow in the summary; the method slot stays empty and the name is unchanged.
        write("webapp/WEB-INF/controller.xml",
                "<root>\n<request-map uri=\"/x\">\n<event type=\"java\" path=\"orderHandler\"/>\n"
                        + "</request-map>\n</root>\n");

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule("r"), "h"), p -> true,
                sink::add);

        String id = "entrypoint.profile:webapp/WEB-INF/controller.xml#/x";
        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.id()).isEqualTo(id);
            assertThat(a.fields()).containsEntry("handlerType", "orderHandler")
                    .containsEntry("handlerLineStart", 3)
                    .containsEntry("handlerLineEnd", 3)
                    .doesNotContainKey("handlerMethod");
            assertThat(a.name()).isEqualTo("/x");
            assertThat(a.summary()).isEqualTo("XML-config entrypoint /x → orderHandler");
            assertThat(a.searchableText()).isEqualTo(id + " /x /x orderHandler  ");
        });
        assertThat(sink).isEmpty();
    }

    @Test
    void briefRouteShapeWithoutMethodAttributeMintsTheRouteWithItsHandlerReference() throws Exception {
        write("config/routes.xml",
                "<routes>\n  <route name=\"submitOrder\" handler=\"orderHandler\"/>\n</routes>\n");
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("classAttribute", "handler");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("files", List.of("**/routes.xml"));
        r.put("element", "route");
        r.put("idAttributes", List.of("name"));
        r.put("handler", handler);

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(r, "h"), p -> true, sink::add);

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.id()).isEqualTo("entrypoint.profile:config/routes.xml#submitOrder");
            assertThat(a.fields()).containsEntry("handlerType", "orderHandler")
                    .containsEntry("handlerLineStart", 2)
                    .containsEntry("handlerLineEnd", 2)
                    .doesNotContainKey("handlerMethod");
            // Feature 511: a rule with no methodAttribute is class-only by construction.
            assertThat(a.summary()).isEqualTo("XML-config entrypoint submitOrder → orderHandler");
            assertThat(a.searchableText())
                    .isEqualTo("entrypoint.profile:config/routes.xml#submitOrder submitOrder  orderHandler  ");
        });
        assertThat(sink).isEmpty();
    }

    // ----------------------------------------------------------------- Feature 511 (T002, FR-001–FR-003)

    @Test
    void aFullHandlersSummaryAndTextAreExactlyAsBefore() throws Exception {
        writeController();

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule("r"), "h"), p -> true,
                sink::add);

        String id = "entrypoint.profile:webapp/WEB-INF/controller.xml#/x";
        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.summary()).isEqualTo("XML-config entrypoint /x → com.x.H#go");
            assertThat(a.searchableText()).isEqualTo(id + " /x /x com.x.H go ");
        });
    }

    @Test
    void anElementWithoutAHandlerKeepsTheTextAndSummaryWithoutAnArrow() throws Exception {
        // A matching child without the class attribute, and one whose class is blank: neither is a handler.
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\"><event type=\"java\"/></request-map>"
                        + "<request-map uri=\"/y\"><event type=\"java\" path=\"  \"/></request-map></root>\n");

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule("r"), "h"), p -> true,
                sink::add);

        assertThat(artifacts).extracting(Artifact::summary)
                .containsExactly("XML-config entrypoint /x", "XML-config entrypoint /y");
        assertThat(artifacts).extracting(Artifact::searchableText).containsExactly(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/x /x /x   ",
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/y /y /y   ");
        assertThat(artifacts).allSatisfy(a -> assertThat(a.fields()).doesNotContainKey("handlerType"));
    }

    @Test
    void aClassOnlyValueIsTrimmedInTheTextAndSummary() throws Exception {
        write("webapp/WEB-INF/controller.xml",
                "<root><request-map uri=\"/x\"><event type=\"java\" path=\"  com.acme.order.OrderEvents \"/>"
                        + "</request-map></root>\n");

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(rule("r"), "h"), p -> true,
                sink::add);

        String id = "entrypoint.profile:webapp/WEB-INF/controller.xml#/x";
        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.fields()).containsEntry("handlerType", "com.acme.order.OrderEvents");
            assertThat(a.summary()).isEqualTo("XML-config entrypoint /x → com.acme.order.OrderEvents");
            assertThat(a.searchableText()).isEqualTo(id + " /x /x com.acme.order.OrderEvents  ");
        });
    }

    @Test
    void aMethodLessJavaServiceGetsItsLocationInTheTextAndSummary() throws Exception {
        write("servicedef/services.xml",
                "<services>\n<service name=\"reviewAcmeOrder\" engine=\"java\""
                        + " location=\"com.acme.order.OrderServices\"/>\n"
                        + "<service name=\"storeAcmeOrder\" engine=\"entity-auto\""
                        + " default-entity-name=\"AcmeOrder\"/>\n"
                        + "</services>\n");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("kind", "entrypoint.profile.service");
        r.put("files", List.of("**/services.xml"));
        r.put("element", "service");
        r.put("idAttributes", List.of("name"));
        r.put("handler", Map.of("where", Map.of("engine", "java"), "classAttribute", "location",
                "methodAttribute", "invoke"));
        r.put("engineAttribute", "engine");

        List<Artifact> artifacts = extractor.extract(projectRoot, profile(r, "h"), p -> true, sink::add);

        String prefix = "entrypoint.profile.service:servicedef/services.xml#";
        assertThat(artifacts).extracting(Artifact::summary).containsExactly(
                "XML-config entrypoint reviewAcmeOrder → com.acme.order.OrderServices",
                "XML-config entrypoint storeAcmeOrder");
        assertThat(artifacts).extracting(Artifact::searchableText).containsExactly(
                prefix + "reviewAcmeOrder reviewAcmeOrder  com.acme.order.OrderServices  ",
                prefix + "storeAcmeOrder storeAcmeOrder    ");
    }
}
