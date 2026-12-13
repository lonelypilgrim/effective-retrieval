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
 * Feature 261 (T020 multi-file routing slice, US1) — the rule's {@code files} ant-globs route extraction to
 * the matching files only: a rule scoped to one path matches file A and NOT file B (B's elements are never
 * minted even though they would match the element selector), and the per-file accept predicate (coordinator
 * file-selection) excludes a file before it is read. Exact assertions on the routed id set.
 */
class EntrypointXmlGlobRoutingTest {

    @TempDir
    Path projectRoot;

    private final EntrypointXmlArtifactExtractor extractor = new EntrypointXmlArtifactExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> rule(List<String> files) {
        Map<String, Object> handler = new LinkedHashMap<>();
        handler.put("childElement", "event");
        handler.put("where", Map.of("type", "java"));
        handler.put("classAttribute", "path");
        handler.put("methodAttribute", "invoke");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("name", "ofbiz.controller");
        r.put("files", files);
        r.put("element", "request-map");
        r.put("idAttributes", List.of("uri"));
        r.put("urlAttribute", "uri");
        r.put("handler", handler);
        return r;
    }

    private ProjectProfile profile(List<String> files) {
        return new ProjectProfile("t", projectRoot, List.of(), List.of(),
                Map.of("entrypoint-xml", Map.of("rules", List.of(rule(files)))), List.of(), Map.of(), "h");
    }

    private static final String A_XML =
            "<root><request-map uri=\"/a\"><event type=\"java\" path=\"c.A\" invoke=\"a\"/></request-map></root>\n";
    private static final String B_XML =
            "<root><request-map uri=\"/b\"><event type=\"java\" path=\"c.B\" invoke=\"b\"/></request-map></root>\n";

    @Test
    void ruleAppliesOnlyToFilesMatchingItsGlob() throws Exception {
        write("webapp/WEB-INF/controller.xml", A_XML);
        write("other/random.xml", B_XML);

        List<Artifact> artifacts = extractor.extract(projectRoot,
                profile(List.of("**/WEB-INF/controller.xml")), p -> true, sink::add);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/a");
    }

    @Test
    void acceptPredicateExcludesAFileBeforeItIsRead() throws Exception {
        write("webapp/WEB-INF/controller.xml", A_XML);
        write("admin/WEB-INF/controller.xml", B_XML);

        // The rule glob matches BOTH controller.xml files, but the coordinator accept predicate excludes
        // anything under admin/ → only the webapp one is minted.
        List<Artifact> artifacts = extractor.extract(projectRoot,
                profile(List.of("**/WEB-INF/controller.xml")),
                rel -> !rel.startsWith("admin/"), sink::add);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/a");
        assertThat(sink).isEmpty();
    }

    @Test
    void multipleGlobsUnionTheirMatchedFiles() throws Exception {
        write("webapp/WEB-INF/controller.xml", A_XML);
        write("svc/WEB-INF/requestmaps.xml", B_XML);

        List<Artifact> artifacts = extractor.extract(projectRoot,
                profile(List.of("**/controller.xml", "**/requestmaps.xml")), p -> true, sink::add);

        assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(
                "entrypoint.profile:webapp/WEB-INF/controller.xml#/a",
                "entrypoint.profile:svc/WEB-INF/requestmaps.xml#/b");
    }
}
