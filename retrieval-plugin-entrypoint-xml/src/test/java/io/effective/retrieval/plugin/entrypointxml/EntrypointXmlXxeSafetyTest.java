package io.effective.retrieval.plugin.entrypointxml;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 261 (T019, US1/FR-011, SC-005) — XXE hardening: DTD-bearing, external-general-entity,
 * external-parameter-entity, and billion-laughs inputs must NOT crash/hang/silently-partial, perform NO
 * entity expansion and NO network/file fetch, and surface a per-file {@code entrypoint.profile.parse_error}
 * WARN while OTHER files still process. The hardening is inherited from the XXE-hardened
 * {@code XmlStaxStackParser} (SUPPORT_DTD=false, external entities off); this test pins it through the
 * plugin's index path. RED-first per Constitution IV (authored before the parser wiring).
 */
class EntrypointXmlXxeSafetyTest {

    @TempDir
    Path projectRoot;

    private final EntrypointXmlArtifactExtractor extractor = new EntrypointXmlArtifactExtractor();
    private final List<Diagnostic> sink = new ArrayList<>();

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private ProjectProfile profile() {
        Map<String, Object> handler = Map.of("childElement", "event",
                "where", Map.of(), "classAttribute", "path", "methodAttribute", "invoke");
        Map<String, Object> rule = Map.of("name", "r", "files", List.of("**/WEB-INF/*.xml"),
                "element", "request-map", "where", Map.of(), "idAttributes", List.of("uri"),
                "urlAttribute", "uri", "handler", handler);
        Map<String, Object> pluginSettings = Map.of("entrypoint-xml", Map.of("rules", List.of(rule)));
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), pluginSettings, List.of(),
                Map.of(), "h");
    }

    private List<Artifact> extract() {
        return extractor.extract(projectRoot, profile(), p -> true, sink::add);
    }

    private void assertParseErrorFor(String relativePath) {
        assertThat(sink).anySatisfy(d -> {
            assertThat(d.code()).isEqualTo("entrypoint.profile.parse_error");
            assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
            assertThat(d.sourceLocation()).isEqualTo(relativePath);
        });
    }

    @Test
    @Timeout(30)
    void dtdAndExternalGeneralEntityIsRejectedWithoutExpansionAndOtherFilesProcess() throws Exception {
        Path secret = projectRoot.resolve("secret.txt");
        Files.writeString(secret, "TOP-SECRET", StandardCharsets.UTF_8);
        write("webapp/WEB-INF/xxe.xml",
                "<?xml version=\"1.0\"?>\n"
                        + "<!DOCTYPE root [ <!ENTITY xxe SYSTEM \"file://" + secret + "\"> ]>\n"
                        + "<root><request-map uri=\"&xxe;\">"
                        + "<event type=\"java\" path=\"com.x.H\" invoke=\"h\"/></request-map></root>\n");
        write("webapp/WEB-INF/good.xml",
                "<root><request-map uri=\"/ok\">"
                        + "<event type=\"java\" path=\"com.x.H\" invoke=\"h\"/></request-map></root>\n");

        List<Artifact> artifacts = extract();

        // The good file still produces its artifact; the XXE file is rejected (DTD disabled → parse error).
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("entrypoint.profile:webapp/WEB-INF/good.xml#/ok");
        // No artifact id leaks the secret file content (no entity expansion).
        assertThat(artifacts).noneSatisfy(a -> assertThat(a.id()).contains("TOP-SECRET"));
        assertParseErrorFor("webapp/WEB-INF/xxe.xml");
    }

    @Test
    @Timeout(30)
    void externalParameterEntityIsNotFetchedOrExpanded() throws Exception {
        // With SUPPORT_DTD=false the internal subset (incl. the external parameter entity) is skipped
        // entirely: no file fetch, no expansion. The well-formed body still parses; the entrypoint is
        // minted purely from its own attributes (the route is real) and carries no external content.
        write("webapp/WEB-INF/pe.xml",
                "<?xml version=\"1.0\"?>\n"
                        + "<!DOCTYPE root [ <!ENTITY % pe SYSTEM \"file:///etc/hostname\"> %pe; ]>\n"
                        + "<root><request-map uri=\"/x\">"
                        + "<event type=\"java\" path=\"com.x.H\" invoke=\"h\"/></request-map></root>\n");

        List<Artifact> artifacts = extract();

        // No DTD/external-entity error AND no leaked host content — just the honest /x entrypoint.
        assertThat(sink).noneMatch(d -> d.code().equals("entrypoint.profile.parse_error"));
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("entrypoint.profile:webapp/WEB-INF/pe.xml#/x");
    }

    @Test
    @Timeout(30)
    void billionLaughsDoesNotExpandOrHang() throws Exception {
        write("webapp/WEB-INF/lol.xml",
                "<?xml version=\"1.0\"?>\n"
                        + "<!DOCTYPE lolz [\n"
                        + " <!ENTITY lol \"lol\">\n"
                        + " <!ENTITY lol2 \"&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;\">\n"
                        + " <!ENTITY lol3 \"&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;\">\n"
                        + "]>\n"
                        + "<root><request-map uri=\"&lol3;\"/></root>\n");

        List<Artifact> artifacts = extract();

        // No expansion (DTD disabled) → parse error, no OOM/hang (Timeout guards the hang).
        assertParseErrorFor("webapp/WEB-INF/lol.xml");
        assertThat(artifacts).isEmpty();
    }
}
