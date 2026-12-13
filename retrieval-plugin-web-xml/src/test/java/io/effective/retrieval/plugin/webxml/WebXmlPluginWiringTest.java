package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 — the plugin wires ONE artifact extractor + ONE composite link extractor (routes_to +
 * handled_by) + ONE role classifier, registers the unresolved-INFO budget, and surfaces both link types
 * end-to-end through the {@link LinkContext}. Also covers the malformed-XML parse-failure path.
 */
class WebXmlPluginWiringTest {

    private final WebXmlRetrievalPlugin plugin = new WebXmlRetrievalPlugin();

    @Test
    void exposesOneArtifactExtractorOneLinkExtractorAndOneRoleClassifier() {
        assertThat(plugin.artifactExtractors()).hasSize(1);
        assertThat(plugin.linkExtractors()).hasSize(1);
        assertThat(plugin.roleClassifiers()).hasSize(1)
                .first().isInstanceOf(WebArchitecturalRoleClassifier.class);
    }

    @Test
    void linkExtractorEmitsBothRoutesToAndHandledByOverTheContext() {
        List<Artifact> webArtifacts = new ArrayList<>(new WebXmlArtifactExtractor().extractFromContent(
                "WEB-INF/web.xml", jakarta().getBytes(StandardCharsets.UTF_8), d -> { }));
        webArtifacts.add(javaClass("com.acme.web.DispatcherServlet"));

        LinkContext context = new LinkContext(profile(), lookup(), webArtifacts, LinkExtractionScope.PROJECT_WIDE);
        LinkExtractor extractor = plugin.linkExtractors().get(0);
        List<Link> links = extractor.extract(context);

        assertThat(links).extracting(Link::type)
                .contains("web.routes_to", "web.handled_by");
        // The handled_by unresolved budget is registered (no exception on emitBudgeted of the INFO code).
        assertThat(context.diagnostics()).isNotNull();
    }

    @Test
    void malformedXmlEmitsParseFailureDiagnosticAndNoArtifacts(@TempDir Path projectRoot) throws IOException {
        Path webInf = projectRoot.resolve("src/main/webapp/WEB-INF");
        Files.createDirectories(webInf);
        // Unclosed element → malformed XML.
        Files.writeString(webInf.resolve("web.xml"),
                "<web-app><servlet><servlet-name>x</servlet-name>", StandardCharsets.UTF_8);

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Artifact> artifacts = new WebXmlArtifactExtractor()
                .extract(projectRoot, null, diagnostics::add, p -> true);

        assertThat(artifacts).isEmpty();
        assertThat(diagnostics).anyMatch(d -> WebXmlDiagnosticCodes.PARSE_FAILURE.equals(d.code()));
    }

    private static String jakarta() {
        return "<web-app xmlns=\"https://jakarta.ee/xml/ns/jakartaee\" version=\"6.0\">"
                + "<servlet><servlet-name>dispatcher</servlet-name>"
                + "<servlet-class>com.acme.web.DispatcherServlet</servlet-class></servlet>"
                + "<servlet-mapping><servlet-name>dispatcher</servlet-name>"
                + "<url-pattern>/app/*</url-pattern></servlet-mapping></web-app>";
    }

    private static Artifact javaClass(String fqn) {
        var ev = new io.effective.retrieval.core.api.model.Evidence("java-source", "src/X.java", 1, 1, "",
                "class", io.effective.retrieval.core.api.model.Confidence.EXACT);
        return new Artifact("java.class:" + fqn, "java.class", "root", "X", fqn, "c", fqn, "src/X.java",
                Map.of(), "java-source", "artifacts-1", List.of(ev));
    }

    private static ProjectProfile profile() {
        return new ProjectProfile("p", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "artifacts-1");
    }

    private static ArtifactLookup lookup() {
        return query -> null;
    }
}
