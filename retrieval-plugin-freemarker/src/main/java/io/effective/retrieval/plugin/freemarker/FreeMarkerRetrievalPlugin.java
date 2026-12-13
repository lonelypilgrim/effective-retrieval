package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class FreeMarkerRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "freemarker";
    static final String TEMPLATE_KIND = "ftl.template";
    static final String LINK_TEMPLATE_REFERENCED_BY = "template.referenced_by";
    static final String LINK_TEMPLATE_LOADS_JS = "template.loads_js";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID,
            "0.2.0",
            List.of(),
            List.of(),
            List.of(TEMPLATE_KIND),
            List.of(LINK_TEMPLATE_REFERENCED_BY, LINK_TEMPLATE_LOADS_JS),
            List.of(
                    "freemarker.no_roots_match",
                    "freemarker.malformed_settings",
                    "freemarker.unsafe_path",
                    "freemarker.defaults_displaced",
                    "freemarker.parse_failure",
                    "freemarker.empty_template",
                    "freemarker.file_too_large",
                    // Feature 100 FR-013: redundant_setting when both filePatterns and extensions are set.
                    "freemarker.redundant_setting",
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "freemarker.unknown_setting"),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of("freemarker.template-extractor",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context.pathAwareAcceptor; the freemarker.template artifact derives from each .ftl
                    // file's own content (referenced-by/loads-js are LINK extractors).
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100 FR-007: self-describing config schema.
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            List.of("*.ftl"),
                            "File name glob patterns for FreeMarker templates. Replaces the default " +
                            "when set. Wins over 'extensions' when both are configured (FR-006). " +
                            "CASE-INSENSITIVE."),
                    new PluginConfigKey("extensions", "list<string>",
                            List.of(".ftl"),
                            "Legacy extension list (e.g. [.ftl]). Use filePatterns instead. " +
                            "A .ext entry is sugar for *.ext. Diagnosed as redundant when " +
                            "filePatterns is also set."),
                    new PluginConfigKey("scriptSrcInterpolationPrefixes", "list<string>",
                            null,
                            "String prefixes that identify script src= values as interpolated " +
                            "JS paths (e.g. [/static/js/]). Used for template.loads_js link " +
                            "extraction.")));

    private final FreeMarkerTemplateExtractor extractor = new FreeMarkerTemplateExtractor();
    private final FreeMarkerReverseLinkExtractor reverseLinkExtractor = new FreeMarkerReverseLinkExtractor();
    private final FreeMarkerJsLinkExtractor jsLinkExtractor = new FreeMarkerJsLinkExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public String summarize(Artifact artifact) {
        if (!TEMPLATE_KIND.equals(artifact.kind())) return artifact.summary();
        int includes = listSize(artifact, "includes");
        int macros = listSize(artifact, "macros");
        int modelVars = listSize(artifact, "modelVars");
        int scripts = listSize(artifact, "scriptRefs");
        int forms = listSize(artifact, "formActions");
        int sec = listSize(artifact, "securityExpressions");
        return "FreeMarker template " + artifact.name() + ": " + includes + " include(s), "
                + macros + " macro(s), " + modelVars + " model var(s), " + scripts + " script ref(s), "
                + forms + " form(s), " + sec + " security gate(s)";
    }

    private static int listSize(Artifact artifact, String key) {
        Object o = artifact.fields().get(key);
        return o instanceof java.util.List<?> l ? l.size() : 0;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            List<Artifact> artifacts = extractor.extract(
                    projectRoot, context.projectProfile(), context::emit,
                    context.pathAwareAcceptor(projectRoot));
            return artifacts == null ? List.of() : artifacts;
        });
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            List<Artifact> templates = new ArrayList<>();
            List<Artifact> actions = new ArrayList<>();
            List<Artifact> jsFiles = new ArrayList<>();
            for (Artifact a : context.artifacts()) {
                switch (a.kind()) {
                    case TEMPLATE_KIND -> templates.add(a);
                    case "struts.action" -> actions.add(a);
                    case "js.file" -> jsFiles.add(a);
                    default -> { /* ignore other kinds */ }
                }
            }
            List<Link> links = new ArrayList<>();
            links.addAll(reverseLinkExtractor.extract(templates, actions));
            links.addAll(jsLinkExtractor.extract(templates, jsFiles,
                    readInterpolationPrefixes(context.projectProfile())));
            return links;
        });
    }

    @SuppressWarnings("unchecked")
    private static List<String> readInterpolationPrefixes(ProjectProfile profile) {
        if (profile == null || profile.pluginSettings() == null) return List.of();
        Object fm = profile.pluginSettings().get(PLUGIN_ID);
        if (!(fm instanceof Map<?, ?> map)) return List.of();
        Object raw = map.get("scriptSrcInterpolationPrefixes");
        if (!(raw instanceof List<?> list)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof String s && !s.isBlank()) out.add(s);
        }
        return out;
    }
}
