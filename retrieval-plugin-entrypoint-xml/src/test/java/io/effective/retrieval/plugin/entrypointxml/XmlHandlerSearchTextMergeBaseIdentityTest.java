package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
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
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 511 (SC-002, US3): entrypoint-xml's artifacts, links and diagnostics equal the merge base
 * {@code 870bee68b}'s, except that a class-only artifact (a handler with a class value and no method)
 * gains that value in its {@code summary} and {@code searchableText}, exactly as FR-001/FR-002 state. The
 * expected text under {@code 511/identity-expected/} was written by THIS class run in capture mode against
 * the merge base's production code, never by hand:
 *
 * <pre>
 *   # in a merge-base tree, with this file and the 511/identity fixture copied in:
 *   ./mvnw -o -q -pl retrieval-plugin-entrypoint-xml -am test -Dtest=XmlHandlerSearchTextMergeBaseIdentityTest \
 *       -Dep511.capture=&lt;dir&gt; -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 *
 * <p>The check rewrites each class-only line of the capture, and only those: the merge-base summary and
 * text (computed from the artifact's id, name, URL patterns and service name, and required to occur in the
 * captured line exactly once) are replaced by the 511 summary and text (the same parts plus the trimmed
 * {@code handlerType}). Every other byte of the capture must match. The fixture holds class-only handlers
 * of each shape (a Java class with and without surrounding whitespace, a bean id, a SpEL value, a class
 * named on a rule with no {@code methodAttribute}, a method-less java service), full handlers (including
 * a request-map whose class-only first event is replaced by a full sibling), a service route and an
 * entity-auto service, which have no handler.
 */
class XmlHandlerSearchTextMergeBaseIdentityTest {

    private static final String PREFIX = "XML-config entrypoint ";

    @Test
    void onlyClassOnlyArtifactsChangeAndOnlyInTheirSummaryAndText() throws IOException {
        Rendered rendered = render(fixtureRoot());
        List<Artifact> classOnly = rendered.artifacts().stream()
                .filter(XmlHandlerSearchTextMergeBaseIdentityTest::classOnly).toList();
        // Not vacuous: each side of the rule has elements, and the handlers gave links and a diagnostic.
        assertThat(classOnly).hasSizeGreaterThanOrEqualTo(6);
        assertThat(rendered.artifacts().size() - classOnly.size()).isGreaterThanOrEqualTo(5);
        assertThat(rendered.text().lines().filter(l -> l.startsWith("L "))).isNotEmpty();
        assertThat(rendered.text().lines().filter(l -> l.startsWith("D "))).isNotEmpty();

        String capture = System.getProperty("ep511.capture");
        if (capture != null) {
            Files.createDirectories(Path.of(capture));
            Files.writeString(Path.of(capture, "identity.txt"), rendered.text(), StandardCharsets.UTF_8);
            return;
        }
        String expected = new String(XmlHandlerSearchTextMergeBaseIdentityTest.class
                .getResourceAsStream("/511/identity-expected/identity.txt").readAllBytes(),
                StandardCharsets.UTF_8);
        for (Artifact a : classOnly) {
            String base = textParts(a, mergeBaseSummary(a), mergeBaseText(a));
            String post = textParts(a, summary511(a), text511(a));
            assertThat(base).isNotEqualTo(post);
            assertThat(occurrences(expected, base)).as("merge-base summary and text of %s", a.id()).isOne();
            expected = expected.replace(base, post);
        }
        assertThat(rendered.text()).isEqualTo(expected);
    }

    @Test
    void theFixtureCoversEveryClassOnlyShape() {
        List<String> classOnly = render(fixtureRoot()).artifacts().stream()
                .filter(XmlHandlerSearchTextMergeBaseIdentityTest::classOnly)
                .map(a -> a.fields().get("handlerType").toString()).toList();
        assertThat(classOnly).contains("com.acme.order.OrderEvents", "orderHandler", "#{orderHandler}",
                "com.acme.order.OrderServices");
    }

    private static boolean classOnly(Artifact a) {
        return a.fields().containsKey("handlerType") && !a.fields().containsKey("handlerMethod");
    }

    /** The slice of a rendered artifact line that holds qualified name, summary, text and location. */
    private static String textParts(Artifact a, String summary, String text) {
        return ", " + a.qualifiedName() + ", " + summary + ", " + text + ", " + a.sourceLocation() + ", ";
    }

    private static String serviceClause(Artifact a) {
        Object service = a.fields().get("serviceName");
        return service == null ? "" : " invokes service " + service;
    }

    private static String service(Artifact a) {
        Object service = a.fields().get("serviceName");
        return service == null ? "" : service.toString();
    }

    @SuppressWarnings("unchecked")
    private static String urls(Artifact a) {
        Object urls = a.fields().get("urlPatterns");
        return urls == null ? "" : String.join(" ", (List<String>) urls);
    }

    private static String mergeBaseSummary(Artifact a) {
        return PREFIX + a.name() + serviceClause(a);
    }

    private static String mergeBaseText(Artifact a) {
        return String.join(" ", a.id(), a.name(), urls(a), "", "", service(a));
    }

    private static String summary511(Artifact a) {
        return PREFIX + a.name() + " → " + a.fields().get("handlerType") + serviceClause(a);
    }

    private static String text511(Artifact a) {
        return String.join(" ", a.id(), a.name(), urls(a), a.fields().get("handlerType").toString(), "",
                service(a));
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + 1)) {
            count++;
        }
        return count;
    }

    private static Path fixtureRoot() {
        try {
            return Path.of(XmlHandlerSearchTextMergeBaseIdentityTest.class.getResource("/511/identity").toURI());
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

        Map<String, Object> routes = new LinkedHashMap<>();
        routes.put("name", "acme.routes");
        routes.put("files", List.of("**/routes.xml"));
        routes.put("element", "route");
        routes.put("idAttributes", List.of("name"));
        routes.put("handler", Map.of("classAttribute", "handler"));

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

        return Map.of("entrypoint-xml",
                Map.of("rules", List.of(controllerJava, controllerService, routes, service)));
    }

    private static List<Artifact> otherPlugins() {
        List<Artifact> other = new ArrayList<>();
        other.add(type("com.acme.order.OrderEvents"));
        other.add(method("com.acme.order.OrderEvents", "submit"));
        other.add(method("com.acme.order.OrderEvents", "amend"));
        other.add(type("com.acme.order.OrderServices"));
        other.add(method("com.acme.order.OrderServices", "create"));
        Evidence ev = new Evidence("sql-schema", "db/schema.sql", 1, 1, "", "table", Confidence.EXACT);
        String tableId = ArtifactIds.databaseTable(OfbizEntityTableNaming.deriveTableName("AcmeOrder"));
        other.add(new Artifact(tableId, "db.table", "root", "ACME_ORDER", "ACME_ORDER", "table", "ACME_ORDER",
                "db/schema.sql:L1", Map.of(), "sql-schema", "gen-1", List.of(ev)));
        Evidence bean = new Evidence("spring-beans", "src/main/resources/beans.xml", 7, 7, "orderHandler",
                "Spring XML bean declaration", Confidence.EXACT, EvidencePrecision.EXACT_RANGE);
        other.add(new Artifact(ArtifactIds.springBean("orderHandler"), "spring.bean", "root", "orderHandler",
                "com.acme.order.OrderEvents", "Spring XML bean orderHandler", "orderHandler",
                "src/main/resources/beans.xml", Map.of("className", "com.acme.order.OrderEvents"),
                "spring-beans", "gen-1", List.of(bean)));
        return other;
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

    private record Rendered(List<Artifact> artifacts, String text) {
    }

    private static Rendered render(Path root) {
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(), settings(), List.of(),
                Map.of(), "test");
        List<Diagnostic> artifactDiagnostics = new ArrayList<>();
        List<Artifact> artifacts = new EntrypointXmlArtifactExtractor().extract(root, profile, rel -> true,
                artifactDiagnostics::add);
        List<Artifact> all = new ArrayList<>(artifacts);
        all.addAll(otherPlugins());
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
            out.append("D ").append(canonical(List.of(d.code(), d.severity().name(), d.message(),
                    d.affectedArtifactIds(), String.valueOf(d.sourceLocation()),
                    d.evidence().stream().map(Object::toString).toList(), String.valueOf(d.recommendedAction()),
                    String.valueOf(d.generationId()), String.valueOf(d.producer()), d.details()))).append('\n');
        }
        return new Rendered(artifacts, out.toString());
    }

    private static String canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, String> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), canonical(v)));
            return sorted.toString();
        }
        if (value instanceof List<?> list) {
            return list.stream().map(XmlHandlerSearchTextMergeBaseIdentityTest::canonical).toList().toString();
        }
        return String.valueOf(value);
    }
}
