package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T017, US1) — EXACT {@code web.handled_by} servlet/filter/listener→{@code java.class} when
 * the class FQN is an indexed source type; an EXTERNAL class → INFO diagnostic + NO link (never
 * HEURISTIC); a {@code <jsp-file>} servlet → no link attempt and NO diagnostic.
 */
class WebHandledByLinkExtractorTest {

    private static final String REL = "WEB-INF/web.xml";

    @Test
    void emitsExactHandledByLinkWhenClassIsIndexedAndUnresolvedInfoWhenExternal() {
        List<Diagnostic> webDiagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = new ArrayList<>(
                WebXmlTestSupport.extract("webxml-jakarta/web.xml", REL, webDiagnostics));
        // Index DispatcherServlet's class but NOT EncodingFilter's / BootListener's (externals).
        artifacts.add(javaClass("com.acme.web.DispatcherServlet"));

        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Link> links = new WebHandledByLinkExtractor().extract(artifacts, diagnostics::add);

        // EXACT link servlet → java.class.
        Link handled = links.stream()
                .filter(l -> "web.servlet:WEB-INF/web.xml#dispatcher".equals(l.sourceId()))
                .findFirst().orElseThrow();
        assertThat(handled.type()).isEqualTo("web.handled_by");
        assertThat(handled.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(handled.targetId()).isEqualTo("java.class:com.acme.web.DispatcherServlet");
        assertThat(handled.id()).isEqualTo(
                "web.servlet:WEB-INF/web.xml#dispatcher:web.handled_by:java.class:com.acme.web.DispatcherServlet");
        assertThat(handled.evidence().get(0).lineStart()).isEqualTo(17);

        // EncodingFilter + BootListener are external → unresolved INFO, no link.
        assertThat(links).hasSize(1);
        List<Diagnostic> unresolved = diagnostics.stream()
                .filter(d -> WebXmlDiagnosticCodes.HANDLED_BY_UNRESOLVED.equals(d.code()))
                .toList();
        assertThat(unresolved).hasSize(2);
        assertThat(unresolved).allMatch(d -> d.severity() == DiagnosticSeverity.INFO);
        assertThat(unresolved).extracting(d -> d.details().get("className"))
                .containsExactlyInAnyOrder("com.acme.web.EncodingFilter", "com.acme.web.BootListener");
        // Never a HEURISTIC link.
        assertThat(links).noneMatch(l -> l.confidence() == Confidence.HEURISTIC);
    }

    @Test
    void jspFileServletAttemptsNoLinkAndEmitsNoDiagnostic() {
        List<Diagnostic> webDiagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = new ArrayList<>(
                WebXmlTestSupport.extract("webxml-edge/web.xml", REL, webDiagnostics));

        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Link> links = new WebHandledByLinkExtractor().extract(artifacts, diagnostics::add);

        // The jsp-file servlet 'jspView' (no servletClass) must produce no link and no unresolved diagnostic.
        assertThat(links).noneMatch(l -> l.sourceId().contains("jspView"));
        assertThat(diagnostics).noneMatch(d -> WebXmlDiagnosticCodes.HANDLED_BY_UNRESOLVED.equals(d.code())
                && d.message().contains("jspView"));
    }

    private static Artifact javaClass(String fqn) {
        Evidence evidence = new Evidence("java-source", "src/main/java/X.java", 1, 1, "", "class", Confidence.EXACT);
        return new Artifact("java.class:" + fqn, "java.class", "root", simpleName(fqn), fqn,
                "class " + fqn, fqn, "src/main/java/X.java", Map.of(), "java-source", "artifacts-1",
                List.of(evidence));
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }
}
