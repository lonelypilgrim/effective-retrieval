package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T013) — {@code web.xml} → 4 artifact kinds with exact ids, fields, and element-line
 * evidence; the FR-005 line-disambiguation, the I-2 unhappy paths (duplicate name, empty url-pattern,
 * jsp-file servlet), and the web-fragment root gate.
 */
class WebXmlArtifactExtractorTest {

    private static final String EDGE = "webxml-edge/web.xml";
    private static final String JAKARTA = "webxml-jakarta/web.xml";
    private static final String FRAGMENT = "webxml-fragment/web-fragment.xml";
    private static final String REL = "WEB-INF/web.xml";

    @Test
    void emitsFourKindsWithExactIdsAndElementLineEvidence() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract(JAKARTA, REL, diagnostics);

        Map<String, Artifact> byId = byId(artifacts);
        // servlet
        Artifact servlet = byId.get("web.servlet:WEB-INF/web.xml#dispatcher");
        assertThat(servlet).isNotNull();
        assertThat(servlet.kind()).isEqualTo("web.servlet");
        assertThat(servlet.fields()).containsEntry("servletName", "dispatcher")
                .containsEntry("servletClass", "com.acme.web.DispatcherServlet");
        assertThat(servlet.evidence().get(0).lineStart()).isEqualTo(17);
        assertThat(servlet.evidence().get(0).confidence()).isEqualTo(Confidence.EXACT);
        // filter
        Artifact filter = byId.get("web.filter:WEB-INF/web.xml#encodingFilter");
        assertThat(filter.fields()).containsEntry("filterName", "encodingFilter")
                .containsEntry("filterClass", "com.acme.web.EncodingFilter");
        // listener (class as id suffix)
        Artifact listener = byId.get("web.listener:WEB-INF/web.xml#com.acme.web.BootListener");
        assertThat(listener.fields()).containsEntry("listenerClass", "com.acme.web.BootListener");
        // mapping (servlet) carries singular urlPattern/targetName/targetKind
        Artifact servletMapping = byId.get("web.mapping:WEB-INF/web.xml#servlet:dispatcher:/app/*:23");
        assertThat(servletMapping.kind()).isEqualTo("web.mapping");
        assertThat(servletMapping.fields()).containsEntry("urlPattern", "/app/*")
                .containsEntry("targetName", "dispatcher").containsEntry("targetKind", "servlet");
        // mapping (filter)
        Artifact filterMapping = byId.get("web.mapping:WEB-INF/web.xml#filter:encodingFilter:/*:15");
        assertThat(filterMapping.fields()).containsEntry("targetKind", "filter");

        assertThat(kinds(artifacts)).containsExactlyInAnyOrder(
                "web.listener", "web.filter", "web.mapping", "web.servlet", "web.mapping");
    }

    @Test
    void distinctStarMappingsToDifferentFiltersYieldDistinctLineDisambiguatedIds() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract(EDGE, REL, diagnostics);

        List<String> mappingIds = artifacts.stream()
                .filter(a -> "web.mapping".equals(a.kind()))
                .map(Artifact::id)
                .toList();
        // Two distinct /* filter-mappings (alpha line 30, beta line 34) + the /ghost dangling mapping.
        // The empty-url-pattern servlet-mapping produces NO artifact.
        assertThat(mappingIds).containsExactlyInAnyOrder(
                "web.mapping:WEB-INF/web.xml#filter:alpha:/*:30",
                "web.mapping:WEB-INF/web.xml#filter:beta:/*:34",
                "web.mapping:WEB-INF/web.xml#filter:ghost:/ghost:46");
        assertThat(mappingIds).doesNotHaveDuplicates();
    }

    @Test
    void duplicateServletNameKeepsFirstAndWarns() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract(EDGE, REL, diagnostics);

        List<Artifact> dup = artifacts.stream()
                .filter(a -> "web.servlet".equals(a.kind()) && "dup".equals(a.name()))
                .toList();
        assertThat(dup).hasSize(1);
        // First declaration wins: FirstServlet, not SecondServlet.
        assertThat(dup.get(0).fields()).containsEntry("servletClass", "com.acme.web.FirstServlet");

        List<Diagnostic> dupDiags = diagnostics.stream()
                .filter(d -> WebXmlDiagnosticCodes.DUPLICATE_NAME.equals(d.code()))
                .toList();
        assertThat(dupDiags).hasSize(1);
        assertThat(dupDiags.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(dupDiags.get(0).details()).containsEntry("name", "dup");
    }

    @Test
    void emptyUrlPatternMappingProducesNoArtifactAndWarns() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract(EDGE, REL, diagnostics);

        boolean anyEmptyPattern = artifacts.stream()
                .filter(a -> "web.mapping".equals(a.kind()))
                .anyMatch(a -> "".equals(a.fields().get("urlPattern")));
        assertThat(anyEmptyPattern).isFalse();

        List<Diagnostic> emptyDiags = diagnostics.stream()
                .filter(d -> WebXmlDiagnosticCodes.EMPTY_URL_PATTERN.equals(d.code()))
                .toList();
        assertThat(emptyDiags).hasSize(1);
        assertThat(emptyDiags.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void jspFileServletProducesArtifactWithoutClassFieldAndNoDiagnostic() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract(EDGE, REL, diagnostics);

        Artifact jsp = artifacts.stream()
                .filter(a -> "web.servlet".equals(a.kind()) && "jspView".equals(a.name()))
                .findFirst().orElseThrow();
        assertThat(jsp.fields()).doesNotContainKey("servletClass");
        assertThat(jsp.fields()).containsEntry("jspFile", "/WEB-INF/views/page.jsp");
        // No duplicate/empty diagnostics about the jsp-file servlet itself.
        assertThat(diagnostics).noneMatch(d -> d.message().contains("jspView"));
    }

    @Test
    void webFragmentRootIsNotParsed() {
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract(FRAGMENT, "WEB-INF/web-fragment.xml", diagnostics);

        assertThat(artifacts).isEmpty();
    }

    private static Map<String, Artifact> byId(List<Artifact> artifacts) {
        return artifacts.stream().collect(java.util.stream.Collectors.toMap(Artifact::id, a -> a));
    }

    private static List<String> kinds(List<Artifact> artifacts) {
        return artifacts.stream().map(Artifact::kind).toList();
    }

    @Test
    void multiLineStartTagsAreCitedFromTheirOpeningLineAndIdsKeepTheTagEndLine() {
        // Feature 504: servlet '<' 3 / tag end 4; listener 12 / 13; url-pattern 18 / 19. The filter
        // (8) and the second url-pattern (20) are one-line controls. The mapping id keeps the
        // url-pattern's tag-end line, as before 504 (FR-006).
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract("webxml-multiline/web.xml", REL, diagnostics);

        Map<String, String> evidence = new java.util.LinkedHashMap<>();
        for (Artifact a : artifacts) {
            var e = a.evidence().getFirst();
            evidence.put(a.id(), e.lineStart() + "," + e.lineEnd() + " " + e.precision());
        }
        assertThat(evidence).containsExactlyInAnyOrderEntriesOf(Map.of(
                "web.servlet:" + REL + "#orders", "3,4 EXACT_RANGE",
                "web.filter:" + REL + "#audit", "8,8 EXACT_LINE",
                "web.listener:" + REL + "#com.acme.StartupListener", "12,13 EXACT_RANGE",
                "web.mapping:" + REL + "#servlet:orders:/orders/*:19", "18,19 EXACT_RANGE",
                "web.mapping:" + REL + "#servlet:orders:/legacy/*:20", "20,20 EXACT_LINE"));
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void multiLineStartTagsUnderTheVersion23DoctypeAreCitedFromTheirOpeningLine() {
        // Feature 504 (T024 fold): the 2.3 DOCTYPE goes through the resolver; servlet '<' 5 / tag
        // end 6, url-pattern '<' 12 / tag end 13 (the mapping id keeps 13, FR-006).
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract("webxml-multiline-dtd/web.xml", REL, diagnostics);

        Map<String, String> evidence = new java.util.LinkedHashMap<>();
        for (Artifact a : artifacts) {
            var e = a.evidence().getFirst();
            evidence.put(a.id(), e.lineStart() + "," + e.lineEnd() + " " + e.precision());
        }
        assertThat(evidence).containsExactlyInAnyOrderEntriesOf(Map.of(
                "web.servlet:" + REL + "#orders", "5,6 EXACT_RANGE",
                "web.mapping:" + REL + "#servlet:orders:/orders/*:13", "12,13 EXACT_RANGE"));
        assertThat(diagnostics).isEmpty();
    }
}
