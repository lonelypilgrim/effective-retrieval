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
 * Feature 504 (T005): entrypoint-xml inherits the corrected start line from the SDK element-path
 * parser (no extractor logic change). The matched element is cited from its start tag's opening
 * {@code <} line to its closing line, and a handler child's start line is its own {@code <} line.
 */
class EntrypointXmlStartTagLineTest {

    @TempDir
    Path projectRoot;

    private final List<Diagnostic> sink = new ArrayList<>();

    @Test
    void theBriefsRegistryCitesSubmitOrderFrom40To43AndPingAt44() throws Exception {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<registry xmlns=\"urn:acme:registry\">\n  <!--\n");
        for (int line = 4; line <= 38; line++) {
            xml.append("    acme registry notes, line ").append(line).append('\n');
        }
        xml.append("  -->\n")
                .append("  <service name=\"submitOrder\"\n")                                     // 40
                .append("           handler=\"com.acme.OrderService\"\n")                        // 41
                .append("           method=\"submit\">\n")                                       // 42
                .append("  </service>\n")                                                        // 43
                .append("  <service name=\"ping\" handler=\"com.acme.PingService\" method=\"ping\"/>\n") // 44
                .append("</registry>\n");
        write("config/api-registry.xml", xml.toString());
        Map<String, Object> handler = Map.of("classAttribute", "handler", "methodAttribute", "method");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "acme.registry");
        rule.put("files", List.of("**/api-registry.xml"));
        rule.put("element", "service");
        rule.put("idAttributes", List.of("name"));
        rule.put("handler", handler);

        Map<String, String> cites = cites(extract(rule));

        assertThat(cites).containsExactlyInAnyOrderEntriesOf(Map.of(
                "entrypoint.profile:config/api-registry.xml#submitOrder",
                "40,43 EXACT_RANGE config/api-registry.xml:L40",
                "entrypoint.profile:config/api-registry.xml#ping",
                "44,44 EXACT_RANGE config/api-registry.xml:L44"));
        assertThat(sink).isEmpty();
    }

    @Test
    void aMultiLineHandlerChildStartsOnItsOwnOpeningLine() throws Exception {
        write("webapp/WEB-INF/controller.xml", """
                <site-conf>
                  <request-map
                      uri="/orders">
                    <event
                        type="java"
                        path="com.acme.OrderEvents"
                        invoke="list"/>
                  </request-map>
                </site-conf>
                """);
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("childElement", "event");
        handler.put("where", Map.of("type", "java"));
        handler.put("classAttribute", "path");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("files", List.of("**/controller.xml"));
        rule.put("element", "request-map");
        rule.put("idAttributes", List.of("uri"));
        rule.put("handler", handler);

        List<Artifact> artifacts = extract(rule);

        assertThat(cites(artifacts)).containsExactlyEntriesOf(Map.of(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/orders",
                "2,8 EXACT_RANGE webapp/WEB-INF/controller.xml:L2"));
        assertThat(artifacts.getFirst().fields())
                .containsEntry("handlerLineStart", 4)
                .containsEntry("handlerLineEnd", 7);
    }

    private List<Artifact> extract(Map<String, Object> rule) {
        ProjectProfile profile = new ProjectProfile("t", projectRoot, List.of(), List.of(),
                Map.of("entrypoint-xml", Map.of("rules", List.of(rule))), List.of(), Map.of(), "h");
        return new EntrypointXmlArtifactExtractor().extract(projectRoot, profile, p -> true, sink::add);
    }

    private static Map<String, String> cites(List<Artifact> artifacts) {
        Map<String, String> cites = new LinkedHashMap<>();
        for (Artifact a : artifacts) {
            var e = a.evidence().getFirst();
            cites.put(a.id(), e.lineStart() + "," + e.lineEnd() + " " + e.precision() + " " + a.sourceLocation());
        }
        return cites;
    }

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
