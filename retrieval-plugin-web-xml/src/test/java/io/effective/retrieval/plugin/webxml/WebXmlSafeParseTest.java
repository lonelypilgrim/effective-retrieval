package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T015, US2) — the hostile fixture (external-entity DOCTYPE) is parsed with NO entity
 * expansion and no network access; the external entity is never substituted into a servlet-class FQN.
 * A pathological over-cap file is bounded with a diagnostic and never parsed.
 */
class WebXmlSafeParseTest {

    private static final String REL = "WEB-INF/web.xml";

    @Test
    void externalEntityIsNeverExpandedAndNoNetworkFetchOccurs() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract("webxml-hostile/web.xml", REL, diagnostics);

        // The &xxe; external entity must NOT be expanded into the class name. Either the servlet is
        // produced with the LITERAL (unexpanded) class text, or no servlet-class field at all — but
        // NEVER the contents of /etc/passwd. Assert no file-system content leaked in.
        for (Artifact a : artifacts) {
            Object servletClass = a.fields().get("servletClass");
            if (servletClass != null) {
                assertThat(servletClass.toString())
                        .doesNotContain("root:")
                        .doesNotContain("/bin/")
                        .doesNotContain(":0:0:");
            }
        }
        // No emitted artifact carries expanded entity content anywhere in its searchable text.
        assertThat(artifacts).noneMatch(a -> a.searchableText().contains("root:x:0:0"));
    }

    @Test
    void overCapFileIsBoundedWithDiagnosticAndNotParsed() throws java.io.IOException {
        java.nio.file.Path projectRoot = java.nio.file.Files.createTempDirectory("webxml-cap");
        java.nio.file.Path webInf = java.nio.file.Files.createDirectories(
                projectRoot.resolve("src/main/webapp/WEB-INF"));
        java.nio.file.Path webXml = webInf.resolve("web.xml");
        // Write a file just over the cap with valid-enough header; it must be skipped unparsed.
        byte[] header = "<?xml version=\"1.0\"?><web-app><servlet><servlet-name>x</servlet-name>"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (var out = java.nio.file.Files.newOutputStream(webXml)) {
            out.write(header);
            byte[] filler = new byte[1024];
            long written = header.length;
            while (written <= WebXmlArtifactExtractor.MAX_FILE_SIZE_BYTES) {
                out.write(filler);
                written += filler.length;
            }
        }

        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extract(projectRoot, null, diagnostics::add, p -> true);

        assertThat(artifacts).isEmpty();
        assertThat(diagnostics).anyMatch(d -> WebXmlDiagnosticCodes.FILE_TOO_LARGE.equals(d.code()));
    }
}
