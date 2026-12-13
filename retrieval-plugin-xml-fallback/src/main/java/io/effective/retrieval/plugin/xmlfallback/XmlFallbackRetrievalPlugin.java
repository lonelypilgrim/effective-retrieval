package io.effective.retrieval.plugin.xmlfallback;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.util.List;

/**
 * Feature 294 — opt-in generic XML fallback plugin. Mints {@code xml.element} artifacts only when
 * {@code pluginSettings.xml-fallback.files} globs are configured.
 */
public class XmlFallbackRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "xml-fallback";
    static final String VERSION = "0.1.1";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID,
            VERSION,
            List.of(),
            List.of(),
            List.of(XmlFallbackArtifactExtractor.KIND),
            List.of(),
            List.of(
                    XmlFallbackArtifactExtractor.PARSE_ERROR_CODE,
                    XmlFallbackArtifactExtractor.FILE_TOO_LARGE_CODE,
                    XmlFallbackArtifactExtractor.ELEMENT_CAP_CODE,
                    XmlFallbackConfig.MALFORMED_CODE),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(new PluginConfigKey("files", "list<string>", List.of(),
                            "Ant-style globs selecting unmodeled XML files to index as xml.element artifacts. "
                                    + "Absent/empty/all-invalid ⇒ mint nothing."),
                    new PluginConfigKey("maxElementsPerFile", "number", 1000,
                            "Per-file minted-element cap (≥1). Invalid values fall back to 1000."),
                    new PluginConfigKey("redactKeyPatterns", "list<string>",
                            SecretValueRedactor.DEFAULT_REDACT_KEY_PATTERNS,
                            "Case-insensitive regexes matched against attribute names and element tag names for "
                                    + "value redaction. A non-empty valid override REPLACES defaults; empty or "
                                    + "all-invalid reverts to defaults — redaction cannot be disabled.")),
            List.of(),
            List.of(
                    new StructuralAttribute(XmlFallbackArtifactExtractor.KIND, "tag", Cardinality.SINGLE,
                            MatchStyle.GLOB, Confidence.HEURISTIC),
                    new StructuralAttribute(XmlFallbackArtifactExtractor.KIND, "attributeNames",
                            Cardinality.MULTI, MatchStyle.GLOB, Confidence.HEURISTIC)));

    private final XmlFallbackArtifactExtractor artifactExtractor = new XmlFallbackArtifactExtractor();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> artifactExtractor.extract(projectRoot,
                context.projectProfile(),
                context == null ? null : context.pathAwareAcceptor(projectRoot),
                context == null ? diagnostic -> { } : context::emit));
    }
}
