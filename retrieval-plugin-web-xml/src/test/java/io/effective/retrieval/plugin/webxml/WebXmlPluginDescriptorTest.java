package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T019) — the descriptor declares exactly the kinds/links/diagnostics the plugin emits, the
 * configSchema {@code filePatterns} default is the literal {@code web.xml} (name-only match), and the
 * summarize branches are deterministic and field-built.
 */
class WebXmlPluginDescriptorTest {

    private final WebXmlRetrievalPlugin plugin = new WebXmlRetrievalPlugin();

    @Test
    void descriptorDeclaresEmittedKindsLinksAndDiagnostics() {
        PluginDescriptor descriptor = plugin.descriptor();
        assertThat(descriptor.id()).isEqualTo("web-xml");
        // Feature 477 (FR-005): the walk moved onto PluginNameWalk, so an older index must rebuild.
        // Feature 504 bumped the version so upgraded installs re-extract; pin "not the 503 value".
        assertThat(descriptor.version()).isNotEqualTo("0.2.0");
        assertThat(descriptor.artifactKinds())
                .containsExactlyInAnyOrder("web.servlet", "web.filter", "web.listener", "web.mapping");
        assertThat(descriptor.linkTypes())
                .containsExactlyInAnyOrder("web.routes_to", "web.handled_by");
        assertThat(descriptor.diagnostics()).containsExactlyInAnyOrderElementsOf(WebXmlDiagnosticCodes.all());
    }

    @Test
    void linkTypesSatisfyTheNamespacedLinkTypeRegex() {
        for (String type : plugin.descriptor().linkTypes()) {
            assertThat(type).matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
        }
    }

    @Test
    void filePatternsDefaultIsTheLiteralWebXmlNameOnly() {
        PluginConfigKey filePatterns = plugin.descriptor().configSchema().stream()
                .filter(k -> "filePatterns".equals(k.key()))
                .findFirst().orElseThrow();
        assertThat(filePatterns.defaultValue()).isEqualTo(List.of("web.xml"));
    }

    @Test
    void summarizeIsDeterministicAndFieldBuilt() {
        Artifact servlet = artifact("web.servlet:WEB-INF/web.xml#dispatcher", "web.servlet", "dispatcher",
                Map.of("servletName", "dispatcher", "servletClass", "com.acme.Dispatcher"));
        Artifact mapping = artifact("web.mapping:WEB-INF/web.xml#servlet:dispatcher:/app/*:23", "web.mapping",
                "/app/*", Map.of("urlPattern", "/app/*", "targetName", "dispatcher", "targetKind", "servlet"));

        assertThat(plugin.summarize(servlet)).isEqualTo("web.xml servlet dispatcher → com.acme.Dispatcher");
        assertThat(plugin.summarize(mapping)).isEqualTo("web.xml servlet-mapping /app/* → dispatcher");
        // Deterministic: same input → same output.
        assertThat(plugin.summarize(servlet)).isEqualTo(plugin.summarize(servlet));
    }

    @Test
    void declaredDiagnosticsSupersetOfWhatExtractorEmits() {
        // Drive the extractor over the edge fixture (dup + empty + dangling cases) and confirm every
        // emitted diagnostic code is declared in the descriptor.
        List<Diagnostic> diagnostics = WebXmlTestSupport.newDiagnostics();
        List<Artifact> artifacts = WebXmlTestSupport.extract("webxml-edge/web.xml", "WEB-INF/web.xml", diagnostics);
        new WebRoutesToLinkExtractor().extract(artifacts, diagnostics::add);
        new WebHandledByLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(diagnostics).isNotEmpty();
        assertThat(plugin.descriptor().diagnostics())
                .containsAll(diagnostics.stream().map(Diagnostic::code).distinct().toList());
    }

    private static Artifact artifact(String id, String kind, String name, Map<String, Object> fields) {
        Evidence evidence = new Evidence("web-xml", "WEB-INF/web.xml", 1, 1, "", "x", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, name, "summary", name, "WEB-INF/web.xml", fields,
                "web-xml", "artifacts-1", List.of(evidence));
    }
}
