package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 510 (SC-002, US3): for elements whose handler carries both the class and the method attribute,
 * entrypoint-xml's artifacts, links and diagnostics are byte-identical to the merge base {@code 400578441}.
 * The only exclusions are the two diagnostic codes 510 adds, which by definition the merge base cannot
 * emit. The expected text under {@code 510/identity-expected/} was written by THIS class run in capture
 * mode against the merge base's production code, never by hand:
 *
 * <pre>
 *   # in a merge-base tree, with this file and the 510/identity fixture copied in:
 *   ./mvnw -o -q -pl retrieval-plugin-entrypoint-xml -am test -Dtest=XmlHandlerBeanRefMergeBaseIdentityTest \
 *       -Dep510.capture=&lt;dir&gt; -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 *
 * <p>The fixture holds an OFBiz-shaped controller (an indexed single-line and multi-line java event, an
 * event on a class the index lacks, a service route, a request-map whose first event lacks the method and
 * whose second has both — the merge base skipped the first, and 510 keeps that, final diff gate Opus r1 —
 * and a duplicate id, whose {@code duplicate_id} WARN makes the diagnostic comparison non-empty) and a
 * service definition file (an indexed java
 * service, an entity-auto service with a modelled table, a java service on a class the index lacks). The
 * Java side is synthetic {@code java.class}/{@code java.method} artifacts. The serialisation is canonical
 * (maps sorted, every record component printed), so equal text means equal output.
 */
class XmlHandlerBeanRefMergeBaseIdentityTest {

    /** The codes feature 510 adds; the merge base cannot emit them, so they are excluded from the text. */
    private static final Set<String> CODES_ADDED_BY_510 = Set.of(
            "entrypoint.profile.handler_ref_unresolved", "entrypoint.profile.handler_bean_ambiguous");

    @Test
    void handlerElementsWithBothAttributesGiveTheMergeBaseOutput() throws IOException {
        String actual = render(fixtureRoot());
        // Not vacuous: both fixture files gave artifacts, and the handlers gave links.
        assertThat(actual.lines().filter(l -> l.startsWith("A ")).count()).isGreaterThanOrEqualTo(8);
        assertThat(actual.lines().filter(l -> l.startsWith("L "))).isNotEmpty();
        assertThat(actual.lines().filter(l -> l.startsWith("D "))).isNotEmpty();

        String capture = System.getProperty("ep510.capture");
        if (capture != null) {
            Files.createDirectories(Path.of(capture));
            Files.writeString(Path.of(capture, "identity.txt"), actual, StandardCharsets.UTF_8);
            return;
        }
        String expected = new String(XmlHandlerBeanRefMergeBaseIdentityTest.class
                .getResourceAsStream("/510/identity-expected/identity.txt").readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(actual).isEqualTo(expected);
    }

    private static Path fixtureRoot() {
        try {
            return Path.of(XmlHandlerBeanRefMergeBaseIdentityTest.class.getResource("/510/identity").toURI());
        } catch (URISyntaxException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, Object> settings() {
        Map<String, Object> controllerJava = new LinkedHashMap<>();
        controllerJava.put("name", "acme.controller.java");
        controllerJava.put("files", List.of("**/WEB-INF/controller.xml"));
        controllerJava.put("element", "request-map");
        controllerJava.put("idAttributes", List.of("uri", "method"));
        controllerJava.put("urlAttribute", "uri");
        controllerJava.put("handler", Map.of("childElement", "event", "where", Map.of("type", "java"),
                "classAttribute", "path", "methodAttribute", "invoke"));

        Map<String, Object> controllerService = new LinkedHashMap<>();
        controllerService.put("kind", "entrypoint.profile.service_route");
        controllerService.put("name", "acme.controller.service");
        controllerService.put("files", List.of("**/WEB-INF/controller.xml"));
        controllerService.put("element", "request-map");
        controllerService.put("idAttributes", List.of("uri", "method"));
        controllerService.put("urlAttribute", "uri");
        controllerService.put("join", Map.of("childElement", "event",
                "where", Map.of("type", List.of("service", "service-multi")), "nameAttribute", "invoke",
                "targetKind", "entrypoint.profile.service"));

        Map<String, Object> service = new LinkedHashMap<>();
        service.put("kind", "entrypoint.profile.service");
        service.put("name", "acme.service");
        service.put("files", List.of("**/servicedef/services.xml"));
        service.put("element", "service");
        service.put("idAttributes", List.of("name"));
        service.put("handler", Map.of("where", Map.of("engine", "java"), "classAttribute", "location",
                "methodAttribute", "invoke"));
        service.put("engineAttribute", "engine");
        service.put("declaredTargetAttributes", List.of("default-entity-name", "location"));
        service.put("persistenceTerminal", Map.of("engine", "entity-auto", "linkType", "writes"));

        return Map.of("entrypoint-xml", Map.of("rules", List.of(controllerJava, controllerService, service)));
    }

    private static List<Artifact> javaSide() {
        List<Artifact> java = new ArrayList<>();
        java.add(type("com.acme.order.OrderEvents"));
        java.add(method("com.acme.order.OrderEvents", "submit"));
        java.add(method("com.acme.order.OrderEvents", "cancel"));
        java.add(method("com.acme.order.OrderEvents", "amend"));
        java.add(type("com.acme.order.OrderServices"));
        java.add(method("com.acme.order.OrderServices", "create"));
        Evidence ev = new Evidence("sql-schema", "db/schema.sql", 1, 1, "", "table", Confidence.EXACT);
        String tableId = ArtifactIds.databaseTable(OfbizEntityTableNaming.deriveTableName("AcmeOrder"));
        java.add(new Artifact(tableId, "db.table", "root", "ACME_ORDER", "ACME_ORDER", "table", "ACME_ORDER",
                "db/schema.sql:L1", Map.of(), "sql-schema", "gen-1", List.of(ev)));
        return java;
    }

    private static Artifact type(String fqcn) {
        Evidence ev = new Evidence("java-source", "src/main/java/X.java", 1, 9, "", "class", Confidence.EXACT);
        return new Artifact(ArtifactIds.javaClass(fqcn), "java.class", "root", fqcn, fqcn, "class", fqcn,
                "src/main/java/X.java:L1", Map.of(), "java-source", "gen-1", List.of(ev));
    }

    private static Artifact method(String fqcn, String name) {
        String id = ArtifactIds.javaMethod(fqcn, name, List.of("HttpRequest"));
        Evidence ev = new Evidence("java-source", "src/main/java/X.java", 3, 5, "", "method", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, fqcn + "#" + name, "method", name,
                "src/main/java/X.java:L3", Map.of(), "java-source", "gen-1", List.of(ev));
    }

    private static String render(Path root) {
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(), settings(), List.of(),
                Map.of(), "test");
        List<Diagnostic> artifactDiagnostics = new ArrayList<>();
        List<Artifact> artifacts = new EntrypointXmlArtifactExtractor().extract(root, profile, rel -> true,
                artifactDiagnostics::add);
        List<Artifact> all = new ArrayList<>(artifacts);
        all.addAll(javaSide());
        LinkContext context = new LinkContext(profile, query -> null, all, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new ArrayList<>();
        new EntrypointXmlRetrievalPlugin().linkExtractors().forEach(e -> links.addAll(e.extract(context)));
        List<Diagnostic> diagnostics = new ArrayList<>(artifactDiagnostics);
        diagnostics.addAll(context.diagnostics());

        StringBuilder out = new StringBuilder();
        for (Artifact a : artifacts) {
            out.append("A ").append(canonical(List.of(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(),
                    a.summary(), a.searchableText(), a.sourceLocation(), a.fields(), a.producer(), a.generationId(),
                    a.evidence().stream().map(Object::toString).toList()))).append('\n');
        }
        for (Link l : links) {
            out.append("L ").append(canonical(List.of(l.id(), l.sourceId(), l.targetId(), l.type(),
                    l.confidence().name(), l.reason(), l.fields(), l.producer(), l.generationId(),
                    l.evidence().stream().map(Object::toString).toList()))).append('\n');
        }
        for (Diagnostic d : diagnostics) {
            if (CODES_ADDED_BY_510.contains(d.code())) {
                continue;
            }
            out.append("D ").append(canonical(List.of(d.code(), d.severity().name(), d.message(),
                    d.affectedArtifactIds(), String.valueOf(d.sourceLocation()),
                    d.evidence().stream().map(Object::toString).toList(), String.valueOf(d.recommendedAction()),
                    String.valueOf(d.generationId()), String.valueOf(d.producer()), d.details()))).append('\n');
        }
        return out.toString();
    }

    private static String canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, String> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), canonical(v)));
            return sorted.toString();
        }
        if (value instanceof List<?> list) {
            return list.stream().map(XmlHandlerBeanRefMergeBaseIdentityTest::canonical).toList().toString();
        }
        return String.valueOf(value);
    }
}
