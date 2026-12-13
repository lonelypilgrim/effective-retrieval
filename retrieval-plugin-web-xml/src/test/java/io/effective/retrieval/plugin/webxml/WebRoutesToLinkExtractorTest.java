package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T016, US1) — EXACT {@code web.routes_to} mapping→servlet/filter joins (trimmed,
 * case-sensitive) with element-line evidence; a dangling name → unresolved INFO + NO link.
 */
class WebRoutesToLinkExtractorTest {

    private static final String REL = "WEB-INF/web.xml";

    @Test
    void emitsExactRoutesToLinkForServletAndFilterMappingsWithEvidence() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract("webxml-jakarta/web.xml", REL, diagnostics);

        List<Link> links = new WebRoutesToLinkExtractor().extract(artifacts, diagnostics::add);

        Link servletLink = link(links, "web.mapping:WEB-INF/web.xml#servlet:dispatcher:/app/*:23");
        assertThat(servletLink.targetId()).isEqualTo("web.servlet:WEB-INF/web.xml#dispatcher");
        assertThat(servletLink.type()).isEqualTo("web.routes_to");
        assertThat(servletLink.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(servletLink.id()).isEqualTo(
                "web.mapping:WEB-INF/web.xml#servlet:dispatcher:/app/*:23:web.routes_to:web.servlet:WEB-INF/web.xml#dispatcher");
        assertThat(servletLink.evidence().get(0).sourcePath()).isEqualTo(REL);
        assertThat(servletLink.evidence().get(0).lineStart()).isEqualTo(23);

        Link filterLink = link(links, "web.mapping:WEB-INF/web.xml#filter:encodingFilter:/*:15");
        assertThat(filterLink.targetId()).isEqualTo("web.filter:WEB-INF/web.xml#encodingFilter");
        assertThat(links).hasSize(2);
    }

    @Test
    void danglingMappingNameEmitsUnresolvedDiagnosticAndNoLink() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        // The edge fixture has a filter-mapping for 'ghost', which matches no declared filter.
        List<Artifact> artifacts = WebXmlTestSupport.extract("webxml-edge/web.xml", REL,
                WebXmlTestSupport.newDiagnostics());

        List<Link> links = new WebRoutesToLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).noneMatch(l -> l.sourceId().contains("ghost"));
        List<Diagnostic> unresolved = diagnostics.stream()
                .filter(d -> WebXmlDiagnosticCodes.ROUTES_TO_UNRESOLVED.equals(d.code()))
                .toList();
        assertThat(unresolved).hasSize(1);
        assertThat(unresolved.get(0).severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(unresolved.get(0).details()).containsEntry("targetName", "ghost");
        // alpha + beta DO resolve.
        assertThat(links).anyMatch(l -> l.sourceId().contains("alpha"))
                .anyMatch(l -> l.sourceId().contains("beta"));
    }

    @Test
    void joinTrimsWhitespaceAndIsCaseSensitive() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        // servlet declared as 'Svc'; one mapping names ' Svc ' (trims → match), another 'svc' (case → miss).
        String xml = "<web-app>"
                + "<servlet><servlet-name>Svc</servlet-name><servlet-class>com.acme.S</servlet-class></servlet>"
                + "<servlet-mapping><servlet-name>  Svc  </servlet-name><url-pattern>/a</url-pattern></servlet-mapping>"
                + "<servlet-mapping><servlet-name>svc</servlet-name><url-pattern>/b</url-pattern></servlet-mapping>"
                + "</web-app>";
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extractFromContent(REL, xml.getBytes(java.nio.charset.StandardCharsets.UTF_8), diagnostics::add);

        List<Link> links = new WebRoutesToLinkExtractor().extract(artifacts, diagnostics::add);

        // The trimmed 'Svc' mapping resolves; the lowercase 'svc' mapping does NOT.
        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).contains("/a");
        assertThat(diagnostics).anyMatch(d -> WebXmlDiagnosticCodes.ROUTES_TO_UNRESOLVED.equals(d.code())
                && "svc".equals(d.details().get("targetName")));
    }

    @Test
    void joinTrimsTabsAndNewlinesButNotInternalWhitespace() {
        // gate-4 fix #7 (4b O-2): the name-join trims SURROUNDING whitespace incl. tab/newline (element text
        // is .trim()'d), so a tab/newline-padded mapping name still resolves; but INTERNAL whitespace is NOT
        // collapsed, so 'Sv c' does NOT match the declared 'Svc'.
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        String xml = "<web-app>"
                + "<servlet><servlet-name>Svc</servlet-name><servlet-class>com.acme.S</servlet-class></servlet>"
                // tab + newline padding around the name → trimmed → MATCH on /pad.
                + "<servlet-mapping><servlet-name>\t\nSvc\n\t</servlet-name><url-pattern>/pad</url-pattern></servlet-mapping>"
                // internal space → NOT collapsed → MISS on /inner.
                + "<servlet-mapping><servlet-name>Sv c</servlet-name><url-pattern>/inner</url-pattern></servlet-mapping>"
                + "</web-app>";
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extractFromContent(REL, xml.getBytes(java.nio.charset.StandardCharsets.UTF_8), diagnostics::add);

        List<Link> links = new WebRoutesToLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).hasSize(1);
        assertThat(links.get(0).sourceId()).contains("/pad");
        assertThat(links.get(0).targetId()).isEqualTo("web.servlet:WEB-INF/web.xml#Svc");
        // The internal-whitespace name is a dangling mapping → unresolved INFO, no link.
        assertThat(diagnostics).anyMatch(d -> WebXmlDiagnosticCodes.ROUTES_TO_UNRESOLVED.equals(d.code())
                && "Sv c".equals(d.details().get("targetName")));
    }

    private static Link link(List<Link> links, String sourceId) {
        return links.stream().filter(l -> l.sourceId().equals(sourceId)).findFirst().orElseThrow();
    }
}
