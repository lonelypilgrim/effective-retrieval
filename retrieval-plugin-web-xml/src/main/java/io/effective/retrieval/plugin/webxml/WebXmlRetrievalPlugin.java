package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Feature 150 — the web.xml plugin. Mirrors the struts-xml module: a safe StAX extractor emitting
 * {@code web.servlet}/{@code web.filter}/{@code web.listener}/{@code web.mapping} artifacts, two link
 * extractors ({@code web.routes_to} mapping→servlet/filter, {@code web.handled_by}
 * servlet/filter/listener→{@code java.class}), and a role classifier anchoring ONLY {@code web.mapping}
 * as {@code role.entry}. Core MUST NOT depend on this plugin.
 */
public class WebXmlRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "web-xml";

    /**
     * INFO sample limit for {@code web-xml.handled_by_unresolved} (external framework classes). A real
     * corpus can declare many framework servlets/filters/listeners; FR-007/constitution VI mandate
     * budgeted sampling so the diagnostics list is not flooded. Matches the struts/javascript convention (10).
     */
    private static final int HANDLED_BY_UNRESOLVED_SAMPLE_LIMIT = 10;

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.2.1",
            List.of(), List.of(),
            List.of(WebXmlArtifactExtractor.KIND_SERVLET, WebXmlArtifactExtractor.KIND_FILTER,
                    WebXmlArtifactExtractor.KIND_LISTENER, WebXmlArtifactExtractor.KIND_MAPPING),
            List.of(WebRoutesToLinkExtractor.LINK_TYPE, WebHandledByLinkExtractor.LINK_TYPE),
            WebXmlDiagnosticCodes.all(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("web-xml.xml-extractor",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context.pathAwareAcceptor; servlet/filter/listener/mapping artifacts derive from
                    // each web.xml's own content.
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            List.of(new PluginConfigKey("filePatterns", "list<string>",
                    List.of("web.xml"),
                    "File NAME glob patterns for web.xml deployment descriptors (default: web.xml). "
                            + "Name-only matching — a '*' does not cross '/'; multi-module coverage comes from "
                            + "root-walk resolution, NOT a '**' path glob.")));

    private final WebXmlArtifactExtractor artifactExtractor = new WebXmlArtifactExtractor();
    private final WebRoutesToLinkExtractor routesToLinkExtractor = new WebRoutesToLinkExtractor();
    private final WebHandledByLinkExtractor handledByLinkExtractor = new WebHandledByLinkExtractor();
    private final WebArchitecturalRoleClassifier roleClassifier = new WebArchitecturalRoleClassifier();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> artifactExtractor.extract(
                projectRoot, context.projectProfile(), context::emit,
                context.pathAwareAcceptor(projectRoot), context.parseRunState()));
    }

    /**
     * Feature 477 (FR-009): the prior artifacts the 0.2.0 walk rules exclude (a test-scoped file outside
     * the resolved roots, or anything outside the roots when {@code pluginSettings.web-xml.roots} suppressed
     * the walk) are declared withdrawn, so the shrink guard accepts the upgrade and refuses any other loss.
     */
    @Override
    public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
        return WebXmlWithdrawals.verify(artifacts, context);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            context.budgetDiagnostics(WebXmlDiagnosticCodes.HANDLED_BY_UNRESOLVED,
                    HANDLED_BY_UNRESOLVED_SAMPLE_LIMIT);
            List<Artifact> artifacts = context.artifacts();
            List<io.effective.retrieval.core.api.model.Link> links = new ArrayList<>();
            links.addAll(routesToLinkExtractor.extract(artifacts, context::emit));
            links.addAll(handledByLinkExtractor.extract(artifacts, context::emitBudgeted));
            return links;
        });
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }

    /**
     * Feature 249 (FR-005, D2): the web-xml plugin owns the {@code web.mapping} entrypoint kind. Its
     * handler resolves via the verified TWO-HOP chain {@code web.routes_to} → {@code web.handled_by}
     * (mapping → servlet → handler class) this plugin's link extractors mint.
     */
    @Override
    public List<EntrypointKindDeclaration> entrypointKinds() {
        return List.of(new EntrypointKindDeclaration(WebXmlArtifactExtractor.KIND_MAPPING,
                List.of(WebRoutesToLinkExtractor.LINK_TYPE, WebHandledByLinkExtractor.LINK_TYPE)));
    }

    @Override
    public String summarize(Artifact artifact) {
        return switch (artifact.kind()) {
            case WebXmlArtifactExtractor.KIND_SERVLET -> summarizeServlet(artifact);
            case WebXmlArtifactExtractor.KIND_FILTER -> summarizeFilter(artifact);
            case WebXmlArtifactExtractor.KIND_LISTENER -> summarizeListener(artifact);
            case WebXmlArtifactExtractor.KIND_MAPPING -> summarizeMapping(artifact);
            default -> artifact.summary();
        };
    }

    private static String summarizeServlet(Artifact a) {
        Object clazz = a.fields().get("servletClass");
        Object jsp = a.fields().get("jspFile");
        StringBuilder s = new StringBuilder("web.xml servlet ").append(a.name());
        if (clazz != null) {
            s.append(" → ").append(clazz);
        } else if (jsp != null) {
            s.append(" (jsp-file ").append(jsp).append(")");
        }
        return s.toString();
    }

    private static String summarizeFilter(Artifact a) {
        Object clazz = a.fields().get("filterClass");
        StringBuilder s = new StringBuilder("web.xml filter ").append(a.name());
        if (clazz != null) {
            s.append(" → ").append(clazz);
        }
        return s.toString();
    }

    private static String summarizeListener(Artifact a) {
        Object clazz = a.fields().get("listenerClass");
        return "web.xml listener " + (clazz == null ? a.name() : clazz);
    }

    private static String summarizeMapping(Artifact a) {
        Object pattern = a.fields().get("urlPattern");
        Object targetKind = a.fields().get("targetKind");
        Object targetName = a.fields().get("targetName");
        return "web.xml " + targetKind + "-mapping " + pattern + " → " + targetName;
    }
}
