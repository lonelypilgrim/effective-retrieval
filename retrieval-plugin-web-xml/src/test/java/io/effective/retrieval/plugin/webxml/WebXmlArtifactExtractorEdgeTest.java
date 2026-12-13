package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 — additional behavioral coverage for {@link WebXmlArtifactExtractor}: multiple
 * {@code <url-pattern>} children in one mapping element, CDATA/whitespace-wrapped element text, a
 * class-less listener, searchable-URL content, and a content-less document.
 */
class WebXmlArtifactExtractorEdgeTest {

    private static final String REL = "WEB-INF/web.xml";

    private List<Artifact> parse(String xml, List<Diagnostic> diagnostics) {
        return new WebXmlArtifactExtractor()
                .extractFromContent(REL, xml.getBytes(StandardCharsets.UTF_8), diagnostics::add);
    }

    @Test
    void oneMappingElementWithMultipleUrlPatternsYieldsOneArtifactPerPattern() {
        String xml = "<web-app>"
                + "<filter><filter-name>f</filter-name><filter-class>com.acme.F</filter-class></filter>"
                + "<filter-mapping><filter-name>f</filter-name>"
                + "<url-pattern>*.css</url-pattern><url-pattern>*.js</url-pattern>"
                + "<url-pattern>*.html</url-pattern></filter-mapping>"
                + "</web-app>";
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = parse(xml, diagnostics);

        List<String> patterns = artifacts.stream()
                .filter(a -> "web.mapping".equals(a.kind()))
                .map(a -> (String) a.fields().get("urlPattern"))
                .toList();
        // One web.mapping per url-pattern, all targeting filter 'f'.
        assertThat(patterns).containsExactlyInAnyOrder("*.css", "*.js", "*.html");
        assertThat(artifacts).filteredOn(a -> "web.mapping".equals(a.kind()))
                .allSatisfy(a -> assertThat(a.fields()).containsEntry("targetName", "f"));
    }

    @Test
    void cdataAndWhitespaceWrappedElementTextIsTrimmed() {
        String xml = "<web-app><servlet>"
                + "<servlet-name>  spaced  </servlet-name>"
                + "<servlet-class><![CDATA[com.acme.CdataServlet]]></servlet-class>"
                + "</servlet></web-app>";
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = parse(xml, diagnostics);

        Artifact servlet = artifacts.stream().filter(a -> "web.servlet".equals(a.kind()))
                .findFirst().orElseThrow();
        assertThat(servlet.fields()).containsEntry("servletName", "spaced")
                .containsEntry("servletClass", "com.acme.CdataServlet");
        assertThat(servlet.id()).isEqualTo("web.servlet:WEB-INF/web.xml#spaced");
    }

    @Test
    void listenerWithoutClassStillProducesArtifactWithIndexedId() {
        String xml = "<web-app><listener></listener>"
                + "<listener><listener-class>com.acme.L</listener-class></listener></web-app>";
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = parse(xml, diagnostics);

        List<Artifact> listeners = artifacts.stream()
                .filter(a -> "web.listener".equals(a.kind())).toList();
        assertThat(listeners).hasSize(2);
        // The class-less listener gets an index-based id; the classful one is keyed by class FQN.
        assertThat(listeners).extracting(Artifact::id).containsExactlyInAnyOrder(
                "web.listener:WEB-INF/web.xml#0", "web.listener:WEB-INF/web.xml#com.acme.L");
    }

    @Test
    void urlPatternTextIsSearchable() {
        String xml = "<web-app>"
                + "<servlet><servlet-name>s</servlet-name><servlet-class>com.acme.S</servlet-class></servlet>"
                + "<servlet-mapping><servlet-name>s</servlet-name><url-pattern>/api/v1/*</url-pattern></servlet-mapping>"
                + "</web-app>";
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = parse(xml, diagnostics);

        Artifact mapping = artifacts.stream().filter(a -> "web.mapping".equals(a.kind()))
                .findFirst().orElseThrow();
        // FR-012: the url-pattern appears in name + searchableText so search "/api/v1" works.
        assertThat(mapping.name()).isEqualTo("/api/v1/*");
        assertThat(mapping.searchableText()).contains("/api/v1/*");
    }

    @Test
    void documentWithNoServletFilterListenerProducesNoArtifacts() {
        String xml = "<web-app>\n  <display-name>Empty</display-name>\n</web-app>";
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = parse(xml, diagnostics);

        assertThat(artifacts).isEmpty();
        assertThat(diagnostics).isEmpty();
    }
}
